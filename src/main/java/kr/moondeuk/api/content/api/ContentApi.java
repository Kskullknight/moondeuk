package kr.moondeuk.api.content.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.content.api.dto.*;
import kr.moondeuk.api.shared.auth.LoginMemberId;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;

@Tag(name = "콘텐츠 업로드", description = "노션 페이지·파일을 S3에 저장하고 복습 생성에 쓸 콘텐츠(파일)를 만든다")
public interface ContentApi {

    @Operation(summary = "노션 페이지 업로드",
            description = "선택한 노션 페이지의 마크다운을 서버가 가져와 S3에 저장하고 콘텐츠를 생성한다. "
                    + "같은 페이지를 다시 업로드하면 기존 콘텐츠를 최신 내용으로 덮어쓰고 같은 fileId를 반환한다. "
                    + "가져올 때 LLM 입력 토큰을 재어 저장하고 퀴즈 생성 시 차감될 credits를 응답한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "콘텐츠 생성됨", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "노션 페이지에 학습할 콘텐츠가 없음 / 크기 한도 초과(code=SOURCE_SIZE_EXCEEDED, limit·actual 포함) "
                    + "/ 문서를 읽을 수 없음(code=SOURCE_PARSE_FAILED, fileId·fileName 포함)"),
            @ApiResponse(responseCode = "403", description = "연동 소유자가 아님"),
            @ApiResponse(responseCode = "404", description = "연동 또는 노션 페이지를 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "연동이 폐기됨"),
            @ApiResponse(responseCode = "502", description = "토큰 계산 provider 실패(code=TOKEN_COUNT_FAILED, failureType 포함) — 재시도 가능")
    })
    ContentResponse uploadNotion(@LoginMemberId String memberId,
                                        @RequestBody UploadNotionRequest request);


    @Operation(summary = "파일 업로드 URL 발급",
            description = "파일(md·pdf·txt·doc·docx)을 S3에 직접 PUT할 수 있는 프리사인드 URL(5분 만료)을 발급한다. DB 저장은 complete 시점. "
                    + "fileSize는 필수이며 크기 한도 검증 후 서명(Content-Length)에 바인딩된다 — 신고한 크기와 다른 바디는 S3가 거부한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "발급됨", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "지원하지 않는 파일 형식(code=UNSUPPORTED_FILE_TYPE, fileName·allowedExtensions 포함) "
                    + "/ fileSize 누락·0 이하 / 크기 한도 초과(code=SOURCE_SIZE_EXCEEDED, limit·actual 포함)")
    })
    PresignUploadResponse presignFile(@LoginMemberId String memberId,
                                      @RequestBody PresignUploadRequest request);

    @Operation(summary = "파일 업로드 완료 확정",
            description = "S3에 올린 파일의 존재를 검증하고 콘텐츠를 생성한다. 업로드가 확인되지 않거나 파일이 비어 있으면 400. "
                    + "실제 크기가 한도를 넘으면 400을 반환하고 올라간 객체는 즉시 삭제한다. "
                    + "ppt·pptx는 이 시점에 슬라이드를 페이지당 한 장 이미지의 PDF로 변환해 저장하며 응답의 fileType은 PDF, "
                    + "url은 .pdf 객체다(원본 객체는 보관). 변환 결과가 한도를 넘으면 SOURCE_SIZE_EXCEEDED(actual=PDF 크기). "
                    + "저장한 파일의 LLM 입력 토큰을 재어 저장하고 퀴즈 생성 시 차감될 credits를 응답한다 — 측정 실패는 업로드 실패다.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "콘텐츠 생성됨", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "업로드된 파일을 찾을 수 없거나 파일이 비어 있음 "
                    + "/ 실제 크기가 한도 초과(code=SOURCE_SIZE_EXCEEDED, limit·actual 포함, 객체 즉시 삭제) "
                    + "/ ppt·pptx를 읽을 수 없음(code=SOURCE_CONVERSION_FAILED, fileName 포함 — 손상·암호화·형식 불일치·슬라이드 없음) "
                    + "/ 문서를 읽을 수 없음(code=SOURCE_PARSE_FAILED, fileId·fileName 포함 — 토큰 측정 중 발견)"),
            @ApiResponse(responseCode = "502", description = "원본 읽기 또는 변환 PDF 저장 실패(code=STORAGE_FAILED) "
                    + "/ 토큰 계산 provider 실패(code=TOKEN_COUNT_FAILED, failureType 포함) — 재시도 가능")
    })
    ContentResponse completeFile(@LoginMemberId String memberId,
                                 @PathVariable String contentId,
                                 @RequestBody CompleteUploadRequest request);
}
