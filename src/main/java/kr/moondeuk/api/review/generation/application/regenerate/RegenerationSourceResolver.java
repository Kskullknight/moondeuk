package kr.moondeuk.api.review.generation.application.regenerate;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.topic.domain.Topic;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * DEV-679 재생성 퀴즈의 출처 — 주제가 나온 콘텐츠(topic.file_id)의 sourceFileId·sourceName·sourceType 을 찾아 커맨드에 태깅한다.
 *
 * <p>일반 생성은 파일 루프에서 {@code withSource} 로 태깅하지만(DEV-373) 재생성은 파일 경계가 없어 주제의 file_id 로 역추적한다.
 * 이름·종류는 ① 폴더 안 같은 파일에서 나온 기존 퀴즈의 스냅샷(사용자가 보던 그 이름) ② 없으면 콘텐츠 행(file 테이블) 순으로 찾고,
 * 둘 다 없으면(콘텐츠 삭제 등) 출처 없이 둔다. 복수 파일 폴더는 주제마다 제 파일이 붙는다 — 폴더 대표 파일 하나로 통일하지 않는다.
 */
@Component
public class RegenerationSourceResolver {

    private final ContentRepository contentRepository;

    public RegenerationSourceResolver(ContentRepository contentRepository) {
        this.contentRepository = contentRepository;
    }

    /** 파일 하나의 출처 — 퀴즈 source_file_id·source_name·source_type 에 그대로 실린다. */
    public record Source(String fileId, String name, SourceType type) {

        public QuizCommand tag(QuizCommand command) {
            return command.withSource(fileId, name, type);
        }
    }

    /** 주제들이 나온 파일별 출처(fileId → Source). 이름·종류를 못 찾은 파일은 맵에 없다. */
    public Map<String, Source> resolve(QuizFolder folder, Collection<Topic> topics) {
        Set<String> fileIds = new LinkedHashSet<>();
        for (Topic topic : topics) {
            if (topic.getFileId() != null) {
                fileIds.add(topic.getFileId());
            }
        }
        Map<String, Source> snapshots = new HashMap<>();
        for (Quiz quiz : folder.getQuizzes()) {
            String fileId = quiz.getSourceFileId();
            if (fileId != null && fileIds.contains(fileId) && quiz.getSourceName() != null
                    && quiz.getSourceType() != null) {
                snapshots.putIfAbsent(fileId, new Source(fileId, quiz.getSourceName(), quiz.getSourceType()));
            }
        }
        Map<String, Source> sources = new HashMap<>();
        for (String fileId : fileIds) {
            Source source = snapshots.get(fileId);
            if (source == null) {
                source = contentRepository.findById(fileId).map(RegenerationSourceResolver::fromContent).orElse(null);
            }
            if (source != null) {
                sources.put(fileId, source);
            }
        }
        return sources;
    }

    /** 커맨드 전부에 출처를 태깅한 사본 — source 가 null 이면(출처를 못 찾은 파일) 그대로 돌려준다. */
    public static List<QuizCommand> tag(List<QuizCommand> commands, Source source) {
        if (source == null) {
            return commands;
        }
        return commands.stream().map(source::tag).toList();
    }

    private static Source fromContent(Content content) {
        return new Source(content.getId(), content.getName(),
                content.isFromNotion() ? SourceType.NOTION : SourceType.FILE);
    }
}
