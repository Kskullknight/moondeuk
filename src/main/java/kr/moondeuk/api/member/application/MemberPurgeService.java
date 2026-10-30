package kr.moondeuk.api.member.application;

import kr.moondeuk.api.review.report.domain.FolderReportRepository;
import kr.moondeuk.api.review.report.domain.ReportFreeTrialRepository;
import kr.moondeuk.api.review.topic.domain.ConceptRepository;
import kr.moondeuk.api.review.topic.domain.TopicRepository;
import kr.moondeuk.api.connection.repository.NotionConnectionJpaEntity;
import kr.moondeuk.api.connection.repository.NotionConnectionJpaRepository;
import kr.moondeuk.api.connection.repository.NotionPageJpaRepository;
import kr.moondeuk.api.billing.infrastructure.RevenueCatCustomerDeleter;
import kr.moondeuk.api.content.infrastructure.S3.S3FileDeleter;
import kr.moondeuk.api.content.repository.FileJpaEntity;
import kr.moondeuk.api.content.repository.FileJpaRepository;
import kr.moondeuk.api.content.repository.NotionImageJpaEntity;
import kr.moondeuk.api.content.repository.NotionImageJpaRepository;
import kr.moondeuk.api.exam.repository.ExamJpaRepository;
import kr.moondeuk.api.credit.infrastructure.persistence.CreditTransactionJpaRepository;
import kr.moondeuk.api.credit.infrastructure.persistence.MemberCreditJpaRepository;
import kr.moondeuk.api.invite.domain.InviteRedemption;
import kr.moondeuk.api.invite.infrastructure.persistence.InviteCodeJpaRepository;
import kr.moondeuk.api.invite.infrastructure.persistence.InviteRedemptionJpaRepository;
import kr.moondeuk.api.member.domain.Member;
import kr.moondeuk.api.member.domain.repository.AppleCredentialRepository;
import kr.moondeuk.api.member.domain.repository.RefreshTokenRepository;
import kr.moondeuk.api.member.infrastructure.persistence.MemberJpaRepository;
import kr.moondeuk.api.push.repository.PushScheduleStore;
import kr.moondeuk.api.push.reminder.repository.ReminderStore;
import kr.moondeuk.api.push.repository.PushTokenStore;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobJpaRepository;
import kr.moondeuk.api.review.quiz.repository.QuizFolderJpaEntity;
import kr.moondeuk.api.review.quiz.repository.QuizFolderJpaRepository;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardJpaRepository;
import kr.moondeuk.api.review.reviewlog.repository.ReviewLogJpaRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * 탈퇴 유예 기간이 지난 회원의 데이터를 하드 삭제한다.
 * 전 도메인을 가로지르는 배치 성격이라 도메인 리포지토리 대신 JPA 리포지토리를 직접 쓴다.
 * 주의: 향후 결제(청구) 테이블은 법적 보관 의무 대상 — 이 목록에 추가하지 말 것.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MemberPurgeService {

    private final MemberJpaRepository memberJpaRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final AppleCredentialRepository appleCredentialRepository;
    private final NotionConnectionJpaRepository notionConnectionJpaRepository;
    private final NotionPageJpaRepository notionPageJpaRepository;
    private final QuizFolderJpaRepository quizFolderJpaRepository;
    private final ReviewCardJpaRepository reviewCardJpaRepository;
    private final ReviewLogJpaRepository reviewLogJpaRepository;
    private final QuizGenerationJobJpaRepository quizGenerationJobJpaRepository;
    private final FileJpaRepository fileJpaRepository;
    private final NotionImageJpaRepository notionImageJpaRepository;
    private final ExamJpaRepository examJpaRepository;
    private final S3FileDeleter s3FileDeleter;
    private final InviteCodeJpaRepository inviteCodeJpaRepository;
    private final InviteRedemptionJpaRepository inviteRedemptionJpaRepository;
    private final MemberCreditJpaRepository memberCreditJpaRepository;
    private final CreditTransactionJpaRepository creditTransactionJpaRepository;
    private final RevenueCatCustomerDeleter revenueCatCustomerDeleter;
    private final PushTokenStore pushTokenStore;
    private final PushScheduleStore pushScheduleStore;
    private final ReminderStore reminderStore;
    private final TopicRepository topicRepository;
    private final ConceptRepository conceptRepository;
    private final FolderReportRepository folderReportRepository;
    private final ReportFreeTrialRepository reportFreeTrialRepository;

    @Transactional(readOnly = true)
    public List<Member> findExpired(Instant threshold) {
        return memberJpaRepository.findAllByDeletedAtBefore(threshold);
    }

    @Transactional
    public void purgeMember(String memberId, Instant threshold) {
        // 탈퇴 상태·유예 경과 재검증 — 재로그인(복구) 또는 잘못된 직접 호출을 방어
        var memberOpt = memberJpaRepository.findById(memberId);
        if (memberOpt.isEmpty()) {
            log.warn("탈퇴 회원 purge 건너뜀: 이미 삭제된 row, memberId={}", memberId);
            return;
        }
        var member = memberOpt.get();
        if (member.getDeletedAt() == null || !member.getDeletedAt().isBefore(threshold)) {
            log.warn("탈퇴 회원 purge 건너뜀: 탈퇴 상태가 아니거나 유예 기간이 남아 있음, memberId={}", memberId);
            return;
        }

        // 1. 리뷰 로그/카드 → 퀴즈/폴더 (quiz는 폴더 cascade로 삭제)
        List<QuizFolderJpaEntity> folders = quizFolderJpaRepository.findAllByMemberId(memberId);
        List<String> quizIds = folders.stream()
                .flatMap(folder -> folder.getQuizzes().stream())
                .map(quiz -> quiz.getId())
                .toList();
        if (!quizIds.isEmpty()) {
            reviewLogJpaRepository.deleteAllByQuizIdIn(quizIds);
            reviewCardJpaRepository.deleteAllByQuizIdIn(quizIds);
        }
        // 1.5. 리포트용 주제·개념·획독 기록(DEV-626) — FK 가 없어 폴더 cascade 로 안 지워진다.
        // 소프트 삭제 폴더 포함(findAllByMemberId). 개념은 주제 ID 가 필요하므로 주제보다 먼저 지운다.
        List<String> folderIds = folders.stream().map(QuizFolderJpaEntity::getId).toList();
        conceptRepository.deleteAllByTopicIdIn(topicRepository.findIdsByFolderIdIn(folderIds));
        topicRepository.deleteAllByFolderIdIn(folderIds);
        folderReportRepository.deleteAllByFolderIdIn(folderIds);
        reportFreeTrialRepository.deleteByMemberId(memberId);
        quizFolderJpaRepository.deleteAll(folders);

        // 2. 노션 연동 (페이지 → 연결 순, disconnect와 동일 순서)
        List<NotionConnectionJpaEntity> connections =
                notionConnectionJpaRepository.findAllByMemberId(memberId);
        for (NotionConnectionJpaEntity connection : connections) {
            notionPageJpaRepository.deleteAllByConnectionId(connection.getId());
        }
        notionConnectionJpaRepository.deleteAll(connections);

        // 3. 생성 잡 (엔티티 삭제로 잡 파일 element collection cascade)
        quizGenerationJobJpaRepository.deleteAll(
                quizGenerationJobJpaRepository.findAllByMemberId(memberId));

        // 4. 파일 (S3는 best-effort — 실패해도 DB 삭제 진행)
        List<FileJpaEntity> files = fileJpaRepository.findAllByMemberId(memberId);
        List<String> fileIds = files.stream().map(FileJpaEntity::getId).toList();
        if (!fileIds.isEmpty()) {
            // 노션 이관 이미지의 S3 객체도 함께 삭제 — DB 행은 file FK ON DELETE CASCADE로 정리된다
            for (NotionImageJpaEntity image : notionImageJpaRepository.findAllByFileIdIn(fileIds)) {
                s3FileDeleter.deleteQuietly(image.getUrl());
            }
        }
        for (FileJpaEntity file : files) {
            s3FileDeleter.deleteQuietly(file.getUrl());
        }
        fileJpaRepository.deleteAll(files);

        // 5. 시험 (문항·선지는 cascade)
        examJpaRepository.deleteAll(examJpaRepository.findByOwnerId(memberId));

        // 5.5. 초대 — 코드는 삭제, 귀속 기록은 남기되 member id만 익명화
        //      (invitee_subject_hash는 보존: 재가입 중복 보상 차단 근거. 단방향 해시라 개인 식별 불가)
        inviteCodeJpaRepository.deleteById(memberId);
        List<InviteRedemption> redemptions =
                inviteRedemptionJpaRepository.findAllByInviterMemberIdOrInviteeMemberId(memberId, memberId);
        for (InviteRedemption redemption : redemptions) {
            redemption.anonymizeMember(memberId);
        }
        inviteRedemptionJpaRepository.saveAll(redemptions);

        // 5.6. 크레딧 — 지급형 재화라 법적 보관 의무 없음. 잔액·원장 모두 삭제한다
        //      (재가입 중복 보상 방어는 invite_redemption.invitee_subject_hash가 담당.
        //       purge 후 재가입 시 가입 보너스 재지급은 허용 — 30일 유예가 필요해 어뷰징 비실용).
        memberCreditJpaRepository.deleteById(memberId);
        creditTransactionJpaRepository.deleteAllByMemberId(memberId);

        // 5.7. RevenueCat 고객 데이터 (best-effort — 개인정보처리방침 §5-1 "회원 탈퇴 시 파기" 이행.
        //      우리 쪽 웹훅 이벤트·구독 행은 거래 기록이라 보존, 원격 사본만 삭제한다)
        revenueCatCustomerDeleter.deleteQuietly(memberId);

        // 5.8. 푸시 토큰·발사 예약 (DEV-528)
        pushTokenStore.deleteAllByMemberId(memberId);
        pushScheduleStore.delete(memberId);
        reminderStore.deleteAllByMemberId(memberId);

        // 6. 토큰·회원 본체
        refreshTokenRepository.deleteAllByMemberId(memberId);
        appleCredentialRepository.deleteByMemberId(memberId);
        memberJpaRepository.deleteById(memberId);

        log.info("탈퇴 회원 하드 삭제 완료: memberId={}", memberId);
    }
}
