package kr.moondeuk.api.shared.exception;

import io.sentry.IScopes;
import io.sentry.ScopesAdapter;
import kr.moondeuk.api.credit.exception.InsufficientCreditException;
import kr.moondeuk.api.connection.exception.ConnectionAccessDeniedException;
import kr.moondeuk.api.connection.exception.ConnectionNotFoundException;
import kr.moondeuk.api.connection.exception.ConnectionRequiredException;
import kr.moondeuk.api.connection.exception.ConnectionRevokedException;
import kr.moondeuk.api.connection.exception.ConnectionSyncInProgressException;
import kr.moondeuk.api.connection.exception.NotionApiException;
import kr.moondeuk.api.connection.exception.NotionPageIncompleteException;
import kr.moondeuk.api.connection.exception.NotionPageNotFoundException;
import kr.moondeuk.api.member.exception.*;
import kr.moondeuk.api.invite.exception.AlreadyRedeemedException;
import kr.moondeuk.api.invite.exception.InviteCodeNotFoundException;
import kr.moondeuk.api.invite.exception.MutualInviteException;
import kr.moondeuk.api.invite.exception.RedeemWindowExpiredException;
import kr.moondeuk.api.invite.exception.SelfInviteException;
import kr.moondeuk.api.review.generation.exception.ContentAccessDeniedException;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.review.generation.exception.FairUseExceededException;
import kr.moondeuk.api.review.generation.exception.PdfParseException;
import kr.moondeuk.api.review.generation.exception.PdfProcessingException;
import kr.moondeuk.api.review.generation.exception.LlmInputTokensMissingException;
import kr.moondeuk.api.review.generation.exception.SourceParseException;
import kr.moondeuk.api.review.generation.exception.TokenCountException;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.exception.EmptyNotionPageException;
import kr.moondeuk.api.content.exception.EmptyUploadedFileException;
import kr.moondeuk.api.content.exception.FileNotUploadedException;
import kr.moondeuk.api.content.exception.NotionImageRelocationException;
import kr.moondeuk.api.content.exception.S3ReadException;
import kr.moondeuk.api.content.exception.S3UploadException;
import kr.moondeuk.api.content.exception.SourceConversionException;
import kr.moondeuk.api.content.exception.SourceSizeLimitExceededException;
import kr.moondeuk.api.content.exception.UnsupportedFileTypeException;
import kr.moondeuk.api.review.quiz.exception.EmptyQuizAnswerException;
import kr.moondeuk.api.review.quiz.exception.EmptyQuizChoicesException;
import kr.moondeuk.api.review.quiz.exception.EmptyQuizQuestionException;
import kr.moondeuk.api.review.quiz.exception.QuizFolderAccessDeniedException;
import kr.moondeuk.api.review.quiz.exception.QuizFolderNotFoundException;
import kr.moondeuk.api.review.generation.exception.QuizGenerationJobNotFoundException;
import kr.moondeuk.api.review.quiz.exception.QuizNotFoundException;
import kr.moondeuk.api.review.reviewcard.exception.ReviewCardAccessDeniedException;
import kr.moondeuk.api.review.reviewcard.exception.ReviewCardAlreadyReviewedException;
import kr.moondeuk.api.review.reviewcard.exception.ReviewCardNotActiveException;
import kr.moondeuk.api.review.reviewcard.exception.ReviewCardNotFoundException;
import kr.moondeuk.api.review.report.exception.FolderReportAccessDeniedException;
import kr.moondeuk.api.review.report.exception.FolderReportNotFoundException;
import kr.moondeuk.api.review.report.exception.NoWeakConceptsException;
import kr.moondeuk.api.review.report.exception.RegenerationInProgressException;
import kr.moondeuk.api.review.report.exception.RegenerationPremiumRequiredException;
import kr.moondeuk.api.review.report.exception.ReportAlreadyRegeneratedException;
import kr.moondeuk.api.review.report.exception.ReportFreeTrialUsedException;
import kr.moondeuk.api.review.report.exception.ReportNotLatestException;
import kr.moondeuk.api.review.workbench.exception.WorkbenchRunAccessDeniedException;
import kr.moondeuk.api.review.workbench.exception.WorkbenchRunNotFoundException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Arrays;
import java.util.Optional;

@RestControllerAdvice
public class GlobalExceptionHandler {

    // 502(외부 장애)는 @ExceptionHandler가 처리하는 순간 Sentry 리졸버(체인 맨 뒤)까지 내려가지 않아
    // 조용히 묻힌다. "우리 잘못이 아닌 외부 장애"라고 판정하는 이 자리에서 직접 보고한다.
    // 4xx(사용자 입력 문제)는 보고하지 않는다.
    // IScopes 빈은 sentry.dsn이 있을 때만 자동설정된다(테스트·로컬은 없음) — 없으면 no-op 어댑터로 폴백.
    private final IScopes sentry;

    public GlobalExceptionHandler(Optional<IScopes> sentry) {
        this.sentry = sentry.orElseGet(ScopesAdapter::getInstance);
    }

    @ExceptionHandler({InvalidIdTokenException.class, InvalidRefreshTokenException.class})
    public ProblemDetail handleUnauthorized(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, e.getMessage());
    }

    @ExceptionHandler({IllegalArgumentException.class, EmptyQuizQuestionException.class,
            EmptyQuizAnswerException.class, EmptyQuizChoicesException.class,
            FileNotUploadedException.class,
            EmptyUploadedFileException.class})
    public ProblemDetail handleBadRequest(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    // 업로드 제한 에러(DEV-261)는 클라이언트가 안내 문구를 조립할 수 있도록
    // code + 기준값·초과값을 ProblemDetail 프로퍼티로 함께 내린다.
    @ExceptionHandler(SourceSizeLimitExceededException.class)
    public ProblemDetail handleSourceSizeExceeded(SourceSizeLimitExceededException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
        problem.setProperty("code", "SOURCE_SIZE_EXCEEDED");
        problem.setProperty("limit", e.limitBytes());
        problem.setProperty("actual", e.actualBytes());
        return problem;
    }

    // 일일 공정사용 초과(2026-10 개편) — 토큰 상한 철폐 후 유일한 생성량 가드. 정상 사용자는 닿지 않는
    // 스크립트성 남용 방어선이라 429 로 구분한다. 클라이언트 안내용으로 한도·금일 사용량을 내린다.
    @ExceptionHandler(FairUseExceededException.class)
    public ProblemDetail handleFairUseExceeded(FairUseExceededException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, e.getMessage());
        problem.setProperty("code", "FAIR_USE_EXCEEDED");
        problem.setProperty("limit", e.limit());
        problem.setProperty("used", e.used());
        problem.setProperty("requested", e.requested());
        return problem;
    }

    // 읽지 못한 블록이 남은 페이지. 블록 ID만 주면 사용자가 손을 쓸 수 없으므로
    // 노션 주소를 함께 내려 "이 링크를 연결에 추가하세요"까지 안내할 수 있게 한다.
    @ExceptionHandler(NotionPageIncompleteException.class)
    public ProblemDetail handleNotionPageIncomplete(NotionPageIncompleteException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
        problem.setProperty("code", "NOTION_PAGE_INCOMPLETE");
        problem.setProperty("inaccessibleUrls", e.getInaccessibleUrls());
        problem.setProperty("unresolvedCount", e.getUnresolvedCount());
        return problem;
    }

    @ExceptionHandler(UnsupportedFileTypeException.class)
    public ProblemDetail handleUnsupportedFileType(UnsupportedFileTypeException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
        problem.setProperty("code", "UNSUPPORTED_FILE_TYPE");
        problem.setProperty("fileName", e.getFileName());
        problem.setProperty("allowedExtensions",
                Arrays.stream(FileType.values()).map(FileType::extension).toList());
        return problem;
    }

    @ExceptionHandler({ConnectionAccessDeniedException.class, QuizFolderAccessDeniedException.class,
            ContentAccessDeniedException.class, ReviewCardAccessDeniedException.class,
            WorkbenchRunAccessDeniedException.class, FolderReportAccessDeniedException.class})
    public ProblemDetail handleForbidden(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, e.getMessage());
    }

    @ExceptionHandler({ConnectionNotFoundException.class, NotionPageNotFoundException.class,
            QuizGenerationJobNotFoundException.class, QuizFolderNotFoundException.class,
            QuizNotFoundException.class, ContentNotFoundException.class,
            ReviewCardNotFoundException.class, MemberNotFoundException.class,
            WorkbenchRunNotFoundException.class, FolderReportNotFoundException.class})
    public ProblemDetail handleNotFound(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(InviteCodeNotFoundException.class)
    public ProblemDetail handleInviteCodeNotFound(InviteCodeNotFoundException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
        problem.setProperty("code", "INVITE_CODE_NOT_FOUND");
        return problem;
    }

    @ExceptionHandler({ConnectionSyncInProgressException.class, ConnectionRevokedException.class,
            ConnectionRequiredException.class, ReviewCardNotActiveException.class,
            ReviewCardAlreadyReviewedException.class})
    public ProblemDetail handleConflict(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    // 크레딧 부족 — 클라이언트 부족 시트(초대 유도 CTA)가 수치를 쓸 수 있게 잔액을 함께 내린다.
    @ExceptionHandler(InsufficientCreditException.class)
    public ProblemDetail handleInsufficientCredit(InsufficientCreditException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, e.getMessage());
        problem.setProperty("code", "INSUFFICIENT_CREDIT");
        problem.setProperty("balance", e.getBalance());
        problem.setProperty("requested", e.getRequested());
        return problem;
    }

    @ExceptionHandler(NotionApiException.class)
    public ProblemDetail handleBadGateway(NotionApiException e) {
        sentry.captureException(e);
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, e.getMessage());
    }

    // 이미지 이관 실패는 사용자 입력이 아니라 우리↔노션/S3 구간의 결함이므로 502로 구분한다.
    // 원본 서명 URL(1시간 만료)을 남긴 채 성공 처리하면 곧 깨질 문서가 저장되므로 업로드 전체가 실패한다.
    @ExceptionHandler(NotionImageRelocationException.class)
    public ProblemDetail handleNotionImageRelocationFailed(NotionImageRelocationException e) {
        sentry.captureException(e);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, e.getMessage());
        problem.setProperty("code", "NOTION_IMAGE_RELOCATION_FAILED");
        problem.setProperty("reason", e.getReason());
        problem.setProperty("imageOrder", e.getImageOrder());
        return problem;
    }

    // 빈 노션 페이지는 사용자 쪽 페이지 상태 — 클라이언트가 detail 문장 매칭 없이 분기하도록 code를 내린다.
    // 같은 사실이 PostHog notion_import_failed.reason=notion_page_empty 로도 나간다 (DEV-471).
    @ExceptionHandler(EmptyNotionPageException.class)
    public ProblemDetail handleEmptyNotionPage(EmptyNotionPageException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
        problem.setProperty("code", "NOTION_PAGE_EMPTY");
        return problem;
    }

    // 마크다운 S3 저장 실패는 우리↔S3 구간의 인프라 실패라 502로 구분한다. 핸들러가 삼키면 Spring 통합이
    // 캡처하지 못하므로 Sentry에 직접 보낸다. PostHog reason=storage_failed 와 같은 사실 (DEV-471).
    @ExceptionHandler(S3UploadException.class)
    public ProblemDetail handleS3UploadFailed(S3UploadException e) {
        sentry.captureException(e);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, e.getMessage());
        problem.setProperty("code", "STORAGE_FAILED");
        return problem;
    }

    // 업로드 완료 시점의 원본 객체 읽기 실패(슬라이드 렌더링, DEV-475)도 같은 인프라 구간 — 같은 코드로 502.
    @ExceptionHandler(S3ReadException.class)
    public ProblemDetail handleS3ReadFailed(S3ReadException e) {
        sentry.captureException(e);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, e.getMessage());
        problem.setProperty("code", "STORAGE_FAILED");
        return problem;
    }

    // 업로드 완료 시점의 변환 실패(ppt·pptx 렌더링, DEV-475) — 손상·암호화·형식 불일치는 사용자 파일 문제라 400으로
    // "파일 교체"를 안내한다. 퀴즈 생성 시점의 SOURCE_PARSE_FAILED와 시점이 달라 코드를 분리한다.
    @ExceptionHandler(SourceConversionException.class)
    public ProblemDetail handleSourceConversionFailed(SourceConversionException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
        problem.setProperty("code", "SOURCE_CONVERSION_FAILED");
        problem.setProperty("fileName", e.fileName());
        return problem;
    }

    // PDF 예외는 원인 단계별 코드로 구분한다 — 파일 자체가 문제(교체 필요)인지, 처리 과정 문제인지
    // 클라이언트가 안내를 나눌 수 있게 한다.
    @ExceptionHandler(PdfParseException.class)
    public ProblemDetail handlePdfParseFailed(PdfParseException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
        problem.setProperty("code", "PDF_PARSE_FAILED");
        return problem;
    }

    @ExceptionHandler(PdfProcessingException.class)
    public ProblemDetail handlePdfProcessingFailed(PdfProcessingException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
        problem.setProperty("code", "PDF_PROCESSING_FAILED");
        return problem;
    }

    // 소스 문서를 읽을 수 없음(DEV-475) — 손상·암호화·인코딩 오류는 사용자 파일 문제라 "파일 교체" 안내용 코드로 분리한다.
    // 토큰 검사 단계에서 발견되며(잡 생성·과금 전) provider 장애(TOKEN_COUNT_FAILED 502)와 다르게 Sentry에 보고하지 않는다.
    @ExceptionHandler(SourceParseException.class)
    public ProblemDetail handleSourceParseFailed(SourceParseException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
        problem.setProperty("code", "SOURCE_PARSE_FAILED");
        problem.setProperty("fileId", e.fileId());
        problem.setProperty("fileName", e.fileName());
        return problem;
    }

    // 무료 체험을 이미 다른 리포트에 썼다(DEV-671 후속) — 앱은 체험 버튼을 접고 상세를 다시 불러 '프리미엄으로 열기'로 바꾼다.
    @ExceptionHandler(ReportFreeTrialUsedException.class)
    public ProblemDetail handleReportFreeTrialUsed(ReportFreeTrialUsedException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        problem.setProperty("code", "REPORT_FREE_TRIAL_USED");
        return problem;
    }

    // 약점 재생성(DEV-634) — 409 넷과 403 하나. 앱은 code 로 분기한다.
    @ExceptionHandler(ReportNotLatestException.class)
    public ProblemDetail handleReportNotLatest(ReportNotLatestException e) {
        return conflict(e.getMessage(), "REPORT_NOT_LATEST");
    }

    @ExceptionHandler(ReportAlreadyRegeneratedException.class)
    public ProblemDetail handleReportAlreadyRegenerated(ReportAlreadyRegeneratedException e) {
        return conflict(e.getMessage(), "REPORT_ALREADY_REGENERATED");
    }

    @ExceptionHandler(NoWeakConceptsException.class)
    public ProblemDetail handleNoWeakConcepts(NoWeakConceptsException e) {
        return conflict(e.getMessage(), "NO_WEAK_CONCEPTS");
    }

    @ExceptionHandler(RegenerationInProgressException.class)
    public ProblemDetail handleRegenerationInProgress(RegenerationInProgressException e) {
        ProblemDetail problem = conflict(e.getMessage(), "REGENERATION_IN_PROGRESS");
        problem.setProperty("activeJobId", e.activeJobId());
        return problem;
    }

    @ExceptionHandler(RegenerationPremiumRequiredException.class)
    public ProblemDetail handleRegenerationPremiumRequired(RegenerationPremiumRequiredException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, e.getMessage());
        problem.setProperty("code", "PREMIUM_REQUIRED");
        return problem;
    }

    private static ProblemDetail conflict(String detail, String code) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, detail);
        problem.setProperty("code", code);
        return problem;
    }

    // 저장된 토큰 수 없음(DEV-645) — 서버에 남은 파일 상태 문제라 409. 클라이언트는 "다시 업로드" 안내에 쓴다.
    @ExceptionHandler(LlmInputTokensMissingException.class)
    public ProblemDetail handleLlmInputTokensMissing(LlmInputTokensMissingException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        problem.setProperty("code", "LLM_INPUT_TOKENS_MISSING");
        problem.setProperty("fileId", e.fileId());
        problem.setProperty("fileName", e.fileName());
        return problem;
    }

    // 토큰 계산 실패(DEV-438) — 미지원 입력은 400, provider 측 실패는 502로 구분한다.
    // 손상 문서(INVALID_MEDIA)는 정책 단계에서 SourceParseException으로 바뀌어 여기 오지 않는다(DEV-475).
    @ExceptionHandler(TokenCountException.class)
    public ProblemDetail handleTokenCountFailed(TokenCountException e) {
        boolean providerFailure = e.failureType() == TokenCountException.FailureType.PROVIDER_FAILURE;
        if (providerFailure) {
            sentry.captureException(e);
        }
        HttpStatus status = providerFailure ? HttpStatus.BAD_GATEWAY : HttpStatus.BAD_REQUEST;
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, e.getMessage());
        problem.setProperty("code", "TOKEN_COUNT_FAILED");
        problem.setProperty("failureType", e.failureType().name());
        return problem;
    }

    @ExceptionHandler(RestoreGracePeriodExpiredException.class)
    public ProblemDetail handleRestoreGracePeriodExpired(RestoreGracePeriodExpiredException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        problem.setProperty("code", "RESTORE_GRACE_PERIOD_EXPIRED");
        return problem;
    }

    @ExceptionHandler(MemberNotWithdrawnException.class)
    public ProblemDetail handleMemberNotWithdrawn(MemberNotWithdrawnException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        problem.setProperty("code", "MEMBER_NOT_WITHDRAWN");
        return problem;
    }

    // 약관 동의 없이는 회원을 만들지 않는 가입 계약(QA 2026-09-02) — 클라이언트는 currentVersion으로 동의 화면을 띄운 뒤 재요청한다.
    @ExceptionHandler(TermsAgreementRequiredException.class)
    public ProblemDetail handleTermsAgreementRequired(TermsAgreementRequiredException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.PRECONDITION_REQUIRED, e.getMessage());
        problem.setProperty("code", "TERMS_AGREEMENT_REQUIRED");
        problem.setProperty("currentVersion", e.getCurrentVersion());
        return problem;
    }

    // 구버전 앱이 보지 않은 약관에 동의 처리되는 것을 막는 계약 — 클라이언트는 currentVersion으로 최신 약관을 다시 표시한다.
    @ExceptionHandler(TermsVersionMismatchException.class)
    public ProblemDetail handleTermsVersionMismatch(TermsVersionMismatchException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        problem.setProperty("code", "TERMS_VERSION_MISMATCH");
        problem.setProperty("currentVersion", e.getCurrentVersion());
        return problem;
    }

    @ExceptionHandler(SelfInviteException.class)
    public ProblemDetail handleSelfInvite(SelfInviteException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        problem.setProperty("code", "SELF_INVITE");
        return problem;
    }

    @ExceptionHandler(AlreadyRedeemedException.class)
    public ProblemDetail handleAlreadyRedeemed(AlreadyRedeemedException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        problem.setProperty("code", "ALREADY_REDEEMED");
        return problem;
    }

    @ExceptionHandler(MutualInviteException.class)
    public ProblemDetail handleMutualInvite(MutualInviteException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        problem.setProperty("code", "MUTUAL_INVITE");
        return problem;
    }

    @ExceptionHandler(RedeemWindowExpiredException.class)
    public ProblemDetail handleRedeemWindowExpired(RedeemWindowExpiredException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, e.getMessage());
        problem.setProperty("code", "REDEEM_WINDOW_EXPIRED");
        return problem;
    }
}
