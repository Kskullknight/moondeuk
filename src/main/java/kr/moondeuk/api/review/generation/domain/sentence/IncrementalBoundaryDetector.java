package kr.moondeuk.api.review.generation.domain.sentence;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;

import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.sentence.StreamingChunkingState.Params;
import kr.moondeuk.api.review.generation.domain.sentence.StreamingChunkingState.Pending;

// 증분 streaming 경계 판정(DEV-694) — StreamingBoundaryDetector.detect 를 창 단위로 나눠 돈다. 큐의 청킹 워커가 전사 창이
// 도착할 때마다 그 창의 문장·임베딩만 넘기면(accept), 경계 거리가 확정된 문장까지 판정하고 확정된 청크를 바로 돌려준다. 문서 끝에서
// finish 가 남은 구간·보류분을 내보낸다. 판정 규칙(tau 컷·decideChars 초과 시 top-down 이등분·min 병합 1단계 보류)은 detect 와
// 한 줄씩 같고, 거리도 같은 산식(WindowDistances.distanceAt)이라 결과(경계·emittedAt·availableAt)가 배치와 같다 — 동등성 테스트로 고정.
// - 경계 d[i] 는 오른쪽 window 개 문장이 와야 확정된다 → 문장 i 는 i+window ≤ 받은 수 일 때 판정한다. 끝단은 finish 에서 있는 만큼 평균.
// - 상태는 불변 값(StreamingChunkingState) — 호출마다 새 상태를 돌려주고, 저장·재시작 뒤 그대로 이어 쓸 수 있다.
public final class IncrementalBoundaryDetector {

    private final Params params;

    public IncrementalBoundaryDetector(int maxChars, int minChars, double tau, int decideChars, int window) {
        if (minChars <= 0 || minChars > maxChars) {
            throw new IllegalArgumentException("0 < min ≤ max 이어야 합니다: min=" + minChars + ", max=" + maxChars);
        }
        if (decideChars < maxChars) {
            throw new IllegalArgumentException("판정 글자 수는 max 이상이어야 합니다: decide=" + decideChars + ", max=" + maxChars);
        }
        if (window < 1) {
            throw new IllegalArgumentException("window 는 1 이상: " + window);
        }
        this.params = new Params(maxChars, minChars, tau, decideChars, window);
    }

    public Params params() {
        return params;
    }

    public StreamingChunkingState initialState() {
        return StreamingChunkingState.initial(params);
    }

    public record Step(StreamingChunkingState state, List<EmittedSegment> emitted) {
    }

    // 창 windowIndex 의 문장(창 안 번호 무관 — 전역 번호·창 번호를 다시 단다)과 같은 순서의 임베딩을 받아 판정을 진행한다
    public Step accept(StreamingChunkingState state, int windowIndex, List<Fragment> fragments, List<float[]> embeddings) {
        Cursor cursor = open(state);
        if (windowIndex != state.nextWindow()) {
            throw new IllegalStateException("창 " + state.nextWindow() + " 를 기다리는 중 — 받은 창: " + windowIndex);
        }
        if (fragments.size() != embeddings.size()) {
            throw new IllegalArgumentException("문장 수와 임베딩 수가 다름: " + fragments.size() + " vs " + embeddings.size());
        }
        for (int k = 0; k < fragments.size(); k++) {
            Fragment fragment = fragments.get(k);
            cursor.sentences.add(new Fragment(cursor.received, windowIndex, fragment.pageLabel(), fragment.text()));
            cursor.embeddings.add(embeddings.get(k));
            cursor.received++;
        }
        cursor.nextWindow = windowIndex + 1;
        cursor.computeDistances(false);
        cursor.stepReady();
        return cursor.close(false);
    }

    // 문서 끝 — 끝단 거리를 있는 만큼 평균해 남은 문장을 판정하고, 열린 구간을 max 이하로 쪼개 보류분과 함께 모두 내보낸다
    public Step finish(StreamingChunkingState state) {
        Cursor cursor = open(state);
        cursor.computeDistances(true);
        cursor.stepReady();
        if (cursor.received > 0) {
            int last = cursor.sentence(cursor.received - 1).chunkIndex();
            cursor.resolve(cursor.openStart, cursor.received, last, false);
            cursor.flush(last);
            cursor.openStart = cursor.received;
            cursor.acc = 0;
        }
        return cursor.close(true);
    }

    private Cursor open(StreamingChunkingState state) {
        if (!params.equals(state.params())) {
            throw new IllegalStateException("다른 판정 설정의 상태: " + state.params() + " vs " + params);
        }
        if (state.finished()) {
            throw new IllegalStateException("이미 끝낸 청킹 상태");
        }
        return new Cursor(state);
    }

    // 한 번의 accept/finish 동안만 쓰는 가변 작업 상태 — 끝나면 불변 상태로 접는다
    private final class Cursor {

        private int nextWindow;
        private int received;
        private int stepped;
        private int openStart;
        private int acc;
        private int sentenceBase;
        private final List<Fragment> sentences;
        private int distanceBase;
        private final List<Double> distances;
        private int embeddingBase;
        private final List<float[]> embeddings;
        private Pending pending;
        private int nextSeq;
        private int tauCuts;
        private int maxCuts;
        private int mergedCuts;
        private final List<EmittedSegment> emitted = new ArrayList<>();

        private Cursor(StreamingChunkingState state) {
            this.nextWindow = state.nextWindow();
            this.received = state.received();
            this.stepped = state.stepped();
            this.openStart = state.openStart();
            this.acc = state.acc();
            this.sentenceBase = state.sentenceBase();
            this.sentences = new ArrayList<>(state.sentences());
            this.distanceBase = state.distanceBase();
            this.distances = new ArrayList<>(state.distances());
            this.embeddingBase = state.embeddingBase();
            this.embeddings = new ArrayList<>(state.embeddings());
            this.pending = state.pending();
            this.nextSeq = state.nextSeq();
            this.tauCuts = state.tauCuts();
            this.maxCuts = state.maxCuts();
            this.mergedCuts = state.mergedCuts();
        }

        // 계산 가능한 경계 거리를 채운다 — 오른쪽 창이 다 찼거나(atEnd 면 끝단이라 있는 만큼) 하는 경계까지
        private void computeDistances(boolean atEnd) {
            int window = params.window();
            for (int j = distanceBase + distances.size(); j <= received - 2; j++) {
                if (!atEnd && j + 1 + window > received) {
                    return;
                }
                distances.add(WindowDistances.distanceAt(embeddings, j - embeddingBase, window));
            }
        }

        // 왼쪽 경계 거리가 확정된 문장까지 detect 의 루프 본문을 돈다
        private void stepReady() {
            while (stepped < received && (stepped == 0 || stepped - 1 < distanceBase + distances.size())) {
                step(stepped);
                stepped++;
            }
        }

        private void step(int i) {
            int window = sentence(i).chunkIndex();
            if (params.tau() > 0 && i > openStart && distance(i - 1) > params.tau()) {
                tauCuts++;
                emit(openStart, i, window);
                openStart = i;
                acc = 0;
            }
            acc += sentence(i).chars();
            if (acc > params.decideChars()) {
                openStart = resolve(openStart, i + 1, window, true);
                acc = sum(openStart, i + 1);
            }
        }

        // detect 의 Run.resolve — [start, end) 를 maxChars 이하 조각으로 top-down 이등분(구간 안 최대 거리, 동률은 앞)해 방출.
        // keepLast 면 마지막 조각은 열어 두고 그 시작을 돌려준다
        private int resolve(int start, int end, int window, boolean keepLast) {
            List<int[]> pieces = new ArrayList<>();
            Deque<int[]> work = new ArrayDeque<>();
            work.push(new int[] {start, end});
            while (!work.isEmpty()) {
                int[] seg = work.pop();
                if (sum(seg[0], seg[1]) <= params.maxChars() || seg[1] - seg[0] < 2) {
                    pieces.add(seg);
                    continue;
                }
                int cut = argmax(seg[0], seg[1] - 1);
                maxCuts++;
                work.push(new int[] {cut + 1, seg[1]});
                work.push(new int[] {seg[0], cut + 1});
            }
            pieces.sort(Comparator.comparingInt(p -> p[0]));
            int emitCount = keepLast ? pieces.size() - 1 : pieces.size();
            for (int k = 0; k < emitCount; k++) {
                emit(pieces.get(k)[0], pieces.get(k)[1], window);
            }
            return keepLast ? pieces.get(pieces.size() - 1)[0] : end;
        }

        // detect 의 Run.emit — 하나를 보류해 두고, 다음 세그먼트가 min 미만이면(또는 보류분이 min 미만이면) 합친다
        private void emit(int start, int end, int window) {
            boolean small = sum(start, end) < params.minChars();
            if (small && pending != null) {
                mergedCuts++;
                pending = new Pending(pending.start(), end, window);
                return;
            }
            if (pending != null) {
                if (sum(pending.start(), pending.end()) < params.minChars()) {
                    mergedCuts++;
                    pending = new Pending(pending.start(), end, window);
                    return;
                }
                dispatch(pending, window);
            }
            pending = new Pending(start, end, window);
        }

        private void flush(int window) {
            if (pending != null) {
                dispatch(pending, window);
                pending = null;
            }
        }

        private void dispatch(Pending segment, int availableAt) {
            List<Fragment> members = new ArrayList<>(segment.end() - segment.start());
            for (int i = segment.start(); i < segment.end(); i++) {
                members.add(sentence(i));
            }
            emitted.add(new EmittedSegment(nextSeq++, segment.start(), segment.end(), members,
                    sum(segment.start(), segment.end()), segment.emittedAt(), availableAt));
        }

        // [from, to) 의 최대 거리 경계 — 동률은 낮은 인덱스(detect 와 같음)
        private int argmax(int from, int to) {
            int best = from;
            for (int i = from + 1; i < to; i++) {
                if (distance(i) > distance(best)) {
                    best = i;
                }
            }
            return best;
        }

        private int sum(int from, int to) {
            int total = 0;
            for (int i = from; i < to; i++) {
                total += sentence(i).chars();
            }
            return total;
        }

        private Fragment sentence(int index) {
            return sentences.get(index - sentenceBase);
        }

        private double distance(int index) {
            return distances.get(index - distanceBase);
        }

        // 더는 필요 없는 앞부분을 버리고 불변 상태로 접는다 — 문장은 보류분·열린 구간부터, 거리는 열린 구간부터,
        // 임베딩은 다음에 계산할 경계의 왼쪽 창부터
        private Step close(boolean finished) {
            int keepSentencesFrom = pending != null ? Math.min(pending.start(), openStart) : openStart;
            sentences.subList(0, keepSentencesFrom - sentenceBase).clear();
            sentenceBase = keepSentencesFrom;
            int keepDistancesFrom = Math.min(openStart, distanceBase + distances.size());
            distances.subList(0, keepDistancesFrom - distanceBase).clear();
            distanceBase = keepDistancesFrom;
            int nextDistance = distanceBase + distances.size();
            int keepEmbeddingsFrom = Math.min(received, Math.max(0, nextDistance - params.window() + 1));
            embeddings.subList(0, keepEmbeddingsFrom - embeddingBase).clear();
            embeddingBase = keepEmbeddingsFrom;
            StreamingChunkingState next = new StreamingChunkingState(params, nextWindow, received, stepped, openStart, acc,
                    sentenceBase, sentences, distanceBase, distances, embeddingBase, embeddings, pending, nextSeq,
                    tauCuts, maxCuts, mergedCuts, finished);
            return new Step(next, List.copyOf(emitted));
        }
    }
}
