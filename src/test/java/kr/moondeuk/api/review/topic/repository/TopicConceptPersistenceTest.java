package kr.moondeuk.api.review.topic.repository;

import kr.moondeuk.api.review.topic.domain.Concept;
import kr.moondeuk.api.review.topic.domain.ConceptRepository;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.review.topic.domain.Topic;
import kr.moondeuk.api.review.topic.domain.TopicRepository;
import kr.moondeuk.api.support.AbstractPersistenceTest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// DEV-626: topic·concept 엔티티가 V18 스키마와 맞는지(Hibernate validate 통과 + 라운드트립) 고정한다.
class TopicConceptPersistenceTest extends AbstractPersistenceTest {

    static final Instant NOW = Instant.parse("2026-10-19T08:00:00Z");

    @Autowired
    TopicRepository topicRepository;

    @Autowired
    ConceptRepository conceptRepository;

    @Autowired
    TestEntityManager em;

    @Nested
    class 주제 {

        @Test
        void 저장한_주제는_폴더별로_파일_순서대로_복원된다() {
            // given — 파일 b 의 seq 0 을 먼저 저장해도 (file_id, seq) 순으로 돌아온다
            Topic b0 = Topic.create("folder-1", "file-b", 0, "B-0", "<<<PAGE 1>>>본문 b", KnowledgeType.SCENARIO, NOW);
            Topic a1 = Topic.create("folder-1", "file-a", 1, "A-1", "본문 a1", KnowledgeType.FACT, NOW);
            Topic a0 = Topic.create("folder-1", "file-a", 0, "A-0", "본문 a0", KnowledgeType.FACT, NOW);
            Topic other = Topic.create("folder-2", "file-a", 0, "다른 폴더", "x", KnowledgeType.FACT, NOW);
            topicRepository.saveAll(List.of(b0, a1, a0, other));
            em.flush();
            em.clear();

            // when
            List<Topic> found = topicRepository.findAllByFolderId("folder-1");

            // then
            assertThat(found).extracting(Topic::getTitle).containsExactly("A-0", "A-1", "B-0");
            Topic first = found.get(0);
            assertThat(first.getId()).isEqualTo(a0.getId());
            assertThat(first.getFileId()).isEqualTo("file-a");
            assertThat(first.getSourceText()).isEqualTo("본문 a0");
            assertThat(first.getKnowledgeType()).isEqualTo(KnowledgeType.FACT);
            assertThat(first.getCreatedAt()).isEqualTo(NOW);
            assertThat(found.get(2).getKnowledgeType()).isEqualTo(KnowledgeType.SCENARIO);
        }

        @Test
        void 긴_원문도_mediumtext_에_그대로_저장된다() {
            // given — TEXT 상한(65,535바이트)을 넘는 원문
            String longText = "가".repeat(40_000); // utf8mb4 3바이트 × 40,000 = 120,000바이트
            Topic topic = Topic.create("folder-long", "file-1", 0, "긴 주제", longText, KnowledgeType.FACT, NOW);
            topicRepository.saveAll(List.of(topic));
            em.flush();
            em.clear();

            // when
            List<Topic> found = topicRepository.findAllByFolderId("folder-long");

            // then
            assertThat(found).hasSize(1);
            assertThat(found.get(0).getSourceText()).hasSize(40_000);
        }

        @Test
        void 폴더_목록으로_주제_ID_를_모으고_삭제한다() {
            // given
            Topic t1 = Topic.create("folder-1", "file-a", 0, "t1", "x", KnowledgeType.FACT, NOW);
            Topic t2 = Topic.create("folder-2", "file-a", 0, "t2", "x", KnowledgeType.FACT, NOW);
            Topic keep = Topic.create("folder-keep", "file-a", 0, "keep", "x", KnowledgeType.FACT, NOW);
            topicRepository.saveAll(List.of(t1, t2, keep));
            em.flush();

            // when
            List<String> ids = topicRepository.findIdsByFolderIdIn(List.of("folder-1", "folder-2"));
            topicRepository.deleteAllByFolderIdIn(List.of("folder-1", "folder-2"));
            em.flush();
            em.clear();

            // then
            assertThat(ids).containsExactlyInAnyOrder(t1.getId(), t2.getId());
            assertThat(topicRepository.findAllByFolderId("folder-1")).isEmpty();
            assertThat(topicRepository.findAllByFolderId("folder-keep")).hasSize(1);
            assertThat(topicRepository.findIdsByFolderIdIn(List.of())).isEmpty();
        }
    }

    @Nested
    class 개념 {

        @Test
        void 주제의_개념을_저장하고_주제_목록으로_조회한다() {
            // given
            Topic topic = Topic.create("folder-1", "file-a", 0, "t", "x", KnowledgeType.FACT, NOW);
            topicRepository.saveAll(List.of(topic));
            Concept c1 = Concept.create(topic.getId(), "응집도", "모듈 내부 요소가 하나의 목적에 얼마나 집중하는가", NOW);
            Concept c2 = Concept.create(topic.getId(), "결합도", "모듈 간 의존 정도", NOW.plusSeconds(1));
            Concept otherTopic = Concept.create("topic-other", "무관", "x", NOW);
            conceptRepository.saveAll(List.of(c1, c2, otherTopic));
            em.flush();
            em.clear();

            // when
            List<Concept> found = conceptRepository.findAllByTopicIdIn(List.of(topic.getId()));

            // then
            assertThat(found).extracting(Concept::getName).containsExactly("응집도", "결합도");
            assertThat(found.get(0).getId()).isEqualTo(c1.getId());
            assertThat(found.get(0).getTopicId()).isEqualTo(topic.getId());
            assertThat(found.get(0).getDefinition()).isEqualTo("모듈 내부 요소가 하나의 목적에 얼마나 집중하는가");
            assertThat(found.get(0).getCreatedAt()).isEqualTo(NOW);
            assertThat(conceptRepository.findAllByTopicIdIn(List.of())).isEmpty();
        }

        @Test
        void 주제_ID_목록으로_개념을_삭제한다() {
            // given
            Concept gone = Concept.create("topic-1", "a", "x", NOW);
            Concept keep = Concept.create("topic-keep", "b", "x", NOW);
            conceptRepository.saveAll(List.of(gone, keep));
            em.flush();

            // when
            conceptRepository.deleteAllByTopicIdIn(List.of("topic-1"));
            em.flush();
            em.clear();

            // then
            assertThat(conceptRepository.findAllByTopicIdIn(List.of("topic-1"))).isEmpty();
            assertThat(conceptRepository.findAllByTopicIdIn(List.of("topic-keep"))).hasSize(1);
        }
    }
}
