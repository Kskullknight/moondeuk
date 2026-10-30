package kr.moondeuk.api.review.report.repository;

import kr.moondeuk.api.review.report.domain.FolderReport;
import kr.moondeuk.api.review.report.domain.FolderReportRepository;
import kr.moondeuk.api.review.report.domain.ReportFreeTrialRepository;
import kr.moondeuk.api.support.AbstractPersistenceTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.hibernate.exception.ConstraintViolationException;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// DEV-626: folder_report(획독 기록) 엔티티가 V18 스키마와 맞는지 고정한다. completed_at NULL = 진행 중.
class FolderReportPersistenceTest extends AbstractPersistenceTest {

    static final Instant START = Instant.parse("2026-10-01T00:00:00Z");
    static final Instant DONE = Instant.parse("2026-10-10T12:00:00Z");

    @Autowired
    FolderReportRepository repository;

    @Autowired
    TestEntityManager em;

    @Autowired
    ReportFreeTrialRepository freeTrialRepository;

    @Test
    void 시작한_획독은_진행_중으로_조회되고_완료하면_빠진다() {
        // given
        FolderReport started = FolderReport.start("folder-1", 1, START);
        repository.save(started);
        em.flush();
        em.clear();

        // when
        FolderReport inProgress = repository.findInProgress("folder-1").orElseThrow();
        repository.save(inProgress.complete(DONE));
        em.flush();
        em.clear();

        // then
        assertThat(inProgress.getId()).isEqualTo(started.getId());
        assertThat(inProgress.getCycleNo()).isEqualTo(1);
        assertThat(inProgress.getPeriodStart()).isEqualTo(START);
        assertThat(inProgress.isInProgress()).isTrue();
        assertThat(inProgress.getReadAt()).isNull();
        assertThat(repository.findInProgress("folder-1")).isEmpty();
        FolderReport completed = repository.findAllByFolderId("folder-1").get(0);
        assertThat(completed.getCompletedAt()).isEqualTo(DONE);
        assertThat(completed.isInProgress()).isFalse();
    }

    @Test
    void 읽음_시각이_같은_행에_반영되고_목록은_획독_번호_내림차순이다() {
        // given
        repository.save(FolderReport.start("folder-1", 1, START).complete(DONE));
        FolderReport second = FolderReport.start("folder-1", 2, DONE);
        repository.save(second);
        repository.save(FolderReport.start("folder-other", 1, START));
        em.flush();

        // when
        repository.save(second.complete(DONE.plusSeconds(60)).markRead(DONE.plusSeconds(120)));
        em.flush();
        em.clear();

        // then
        List<FolderReport> reports = repository.findAllByFolderId("folder-1");
        assertThat(reports).extracting(FolderReport::getCycleNo).containsExactly(2, 1);
        assertThat(reports.get(0).getReadAt()).isEqualTo(DONE.plusSeconds(120));
        assertThat(reports.get(1).getReadAt()).isNull();
    }

    @Test
    void 같은_폴더_같은_획독_번호는_유니크_키가_거부한다() {
        // given
        repository.save(FolderReport.start("folder-1", 1, START));
        em.flush();

        // when & then — 동시 시작 경쟁은 (folder_id, cycle_no) 유니크 키가 한 행만 남긴다
        // (TestEntityManager.flush 는 Spring 예외 변환을 거치지 않아 Hibernate 예외가 그대로 온다)
        assertThatThrownBy(() -> {
            repository.save(FolderReport.start("folder-1", 1, START));
            em.flush();
        }).isInstanceOf(ConstraintViolationException.class)
                .hasMessageContaining("uk_folder_report_cycle");
    }

    @Test
    void 폴더_목록으로_획독_기록을_삭제한다() {
        // given
        repository.save(FolderReport.start("folder-1", 1, START));
        repository.save(FolderReport.start("folder-keep", 1, START));
        em.flush();

        // when
        repository.deleteAllByFolderIdIn(List.of("folder-1"));
        em.flush();
        em.clear();

        // then
        assertThat(repository.findAllByFolderId("folder-1")).isEmpty();
        assertThat(repository.findAllByFolderId("folder-keep")).hasSize(1);
    }

    @Test
    void deleteInProgress는_완료_행을_남기고_진행_중_행만_지운다() {
        // given
        repository.save(FolderReport.start("folder-1", 1, START).complete(DONE));
        repository.save(FolderReport.start("folder-1", 2, DONE));
        repository.save(FolderReport.start("folder-other", 1, START));
        em.flush();
        em.clear();

        // when
        int deleted = repository.deleteInProgress("folder-1");
        em.clear();

        // then
        assertThat(deleted).isEqualTo(1);
        assertThat(repository.findAllByFolderId("folder-1")).extracting(FolderReport::getCycleNo).containsExactly(1);
        assertThat(repository.findInProgress("folder-other")).isPresent();
    }

    @Test
    void markRegenerated_뒤_regenerationUsed는_true다() {
        // given
        freeTrialRepository.claim("member-1", "report-1", START);
        em.flush();
        assertThat(freeTrialRepository.regenerationUsed("member-1")).isFalse();
        assertThat(freeTrialRepository.regenerationUsed("member-none")).isFalse();

        // when
        freeTrialRepository.markRegenerated("member-1", DONE);
        em.flush();
        em.clear();

        // then
        assertThat(freeTrialRepository.regenerationUsed("member-1")).isTrue();
    }
}
