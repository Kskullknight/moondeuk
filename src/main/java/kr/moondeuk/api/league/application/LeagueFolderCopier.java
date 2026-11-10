package kr.moondeuk.api.league.application;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileSource;
import kr.moondeuk.api.content.infrastructure.S3.S3ObjectCopier;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.league.exception.LeagueNotFoundException;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.QuizFolderSource;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.reviewcard.application.ReviewCardService;
import kr.moondeuk.api.review.topic.domain.Concept;
import kr.moondeuk.api.review.topic.domain.ConceptRepository;
import kr.moondeuk.api.review.topic.domain.Topic;
import kr.moondeuk.api.review.topic.domain.TopicRepository;
import org.springframework.stereotype.Component;

/**
 * 리그 문제집을 회원의 일반 문제집으로 통째 복사한다(리그 v3 퀴즈 가져가기).
 * 복사: 활성 문항(질문·보기·정답·근거 문장·근거 쪽·출처 이름/타입) + 주제·개념(id 새로 발급, 참조 재매핑)
 * + 원본 파일(file 행 새 id·새 회원, S3 객체는 그 회원 member/ 프리픽스로 CopyObject) + quiz_folder_source.
 * 복습 카드는 새로 초기화(즉시 due). 리그 풀이 기록·리포트·시험은 복사하지 않는다.
 * 원본 file 행이 지워졌으면 그 파일은 복사하지 않고 문항의 출처 파일 id 만 비운다(출처 이름·타입은 남긴다).
 */
@Component
public class LeagueFolderCopier {
    private final QuizFolderRepository folderRepository;
    private final TopicRepository topicRepository;
    private final ConceptRepository conceptRepository;
    private final ContentRepository contentRepository;
    private final S3ObjectCopier s3ObjectCopier;
    private final ReviewCardService reviewCardService;
    private final Clock clock;

    public LeagueFolderCopier(QuizFolderRepository folderRepository, TopicRepository topicRepository,
                              ConceptRepository conceptRepository, ContentRepository contentRepository,
                              S3ObjectCopier s3ObjectCopier, ReviewCardService reviewCardService, Clock clock) {
        this.folderRepository = folderRepository;
        this.topicRepository = topicRepository;
        this.conceptRepository = conceptRepository;
        this.contentRepository = contentRepository;
        this.s3ObjectCopier = s3ObjectCopier;
        this.reviewCardService = reviewCardService;
        this.clock = clock;
    }

    // 새 폴더 id 를 돌려준다. 트랜잭션은 호출부(가져가기 서비스)가 연다.
    public String copy(String sourceFolderId, String memberId, String name) {
        return copy(sourceFolderId, memberId, name, false);
    }

    // 기존 문제집으로 리그 개설: 사본을 리그 문제집(LEAGUE)으로 만든다 — 숨김·복습 카드 없음(생성 파이프라인의 리그 분기와 같다).
    public String copyAsLeagueFolder(String sourceFolderId, String memberId, String name) {
        return copy(sourceFolderId, memberId, name, true);
    }

    private String copy(String sourceFolderId, String memberId, String name, boolean asLeagueFolder) {
        QuizFolder source = folderRepository.findIncludingLeagueById(sourceFolderId)
                .orElseThrow(() -> new LeagueNotFoundException(sourceFolderId));
        Instant now = clock.instant();

        Map<String, String> fileIds = copyFiles(source, memberId, now);

        // 주제·개념 — id 를 새로 발급하고 파일·주제 참조를 바꾼다
        List<Topic> topics = topicRepository.findAllByFolderId(source.getId());
        Map<String, String> topicIds = new HashMap<>();
        topics.forEach(t -> topicIds.put(t.getId(), UUID.randomUUID().toString()));
        List<Concept> concepts = conceptRepository.findAllByTopicIdIn(topics.stream().map(Topic::getId).toList());
        Map<String, String> conceptIds = new HashMap<>();
        concepts.forEach(c -> conceptIds.put(c.getId(), UUID.randomUUID().toString()));

        List<QuizCommand> commands = source.getQuizzes().stream()
                .filter(Quiz::isActive)
                .map(q -> new QuizCommand(q.getQuestion(), q.getAnswer(), q.getChoices(),
                        q.getSourceFileId() == null ? null : fileIds.get(q.getSourceFileId()),
                        q.getSourceName(), q.getSourceType(),
                        q.getTopicId() == null ? null : topicIds.get(q.getTopicId()),
                        q.getConceptId() == null ? null : conceptIds.get(q.getConceptId()),
                        q.getEvidenceSentence(), q.getEvidencePages()))
                .toList();
        List<QuizFolderSource> sources = source.getSources().stream()
                .filter(s -> fileIds.containsKey(s.fileId()))
                .map(s -> new QuizFolderSource(fileIds.get(s.fileId()), s.sourceType()))
                .toList();
        QuizFolder copy = QuizFolder.create(memberId, name, sources, commands).folder();

        // 퀴즈가 주제·개념을 가리키므로 먼저 저장한다(생성 파이프라인과 같은 순서)
        topicRepository.saveAll(topics.stream()
                .map(t -> Topic.createWithId(topicIds.get(t.getId()), copy.getId(),
                        fileIds.getOrDefault(t.getFileId(), t.getFileId()), t.getSeq(), t.getTitle(),
                        t.getSourceText(), t.getKnowledgeType(), now))
                .toList());
        conceptRepository.saveAll(concepts.stream()
                .map(c -> Concept.createWithId(conceptIds.get(c.getId()), topicIds.get(c.getTopicId()), c.getName(),
                        c.getDefinition(), now))
                .toList());
        if (asLeagueFolder) {
            copy.markAsLeagueFolder();
        }
        folderRepository.save(copy);
        if (!asLeagueFolder) {
            reviewCardService.initializeCards(copy.getQuizzes().stream().map(Quiz::getId).toList(), now);
        }
        return copy.getId();
    }

    // 폴더 소스 + 문항 출처 파일. 원본 id → 새 id
    private Map<String, String> copyFiles(QuizFolder source, String memberId, Instant now) {
        Set<String> originals = new LinkedHashSet<>();
        source.getSources().forEach(s -> originals.add(s.fileId()));
        source.getQuizzes().stream().map(Quiz::getSourceFileId).filter(java.util.Objects::nonNull).forEach(originals::add);
        Map<String, String> mapped = new HashMap<>();
        for (String originalId : originals) {
            Content original = contentRepository.findById(originalId).orElse(null);
            if (original == null) {
                continue; // 지워진 원본 — 복사하지 않는다
            }
            String newId = UUID.randomUUID().toString();
            // 키는 가져가는 회원 프리픽스(DEV-364 member/{memberId}/…) + 새 id — 이름 충돌이 없다
            String key = Content.generateKey(memberId, FileSource.FILE, newId, original.getFileType());
            String url = s3ObjectCopier.copy(original.getUrl(), key);
            // 노션 페이지 id 는 복사하지 않는다 — (member, notion_page_id) UNIQUE 이고, 복사본은 내 노션과 무관한 스냅샷이다
            contentRepository.save(Content.reconstitute(newId, memberId, original.getName(), original.getFileType(),
                    original.getFileSize(), url, now, null, original.getLlmInputTokens()));
            mapped.put(originalId, newId);
        }
        return mapped;
    }
}
