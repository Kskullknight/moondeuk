package kr.moondeuk.api.connection.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.connection.api.dto.NotionItemListResponse;

@Tag(name = "노션 항목", description = "캐시된 노션 페이지 목록을 동기화 상태와 함께 평탄 목록으로 조회")
public interface NotionItemApi {
    @Operation(summary = "노션 페이지 목록 조회",
            description = "캐시된 노션 페이지를 {status, items, page, size, totalElements, hasNext} 봉투로 반환한다. "
                    + "계층 없이 제목→노션 ID 순으로 정렬된 평탄 목록이다. connectionId 생략 시 단일 연동을 자동 해석한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "동기화 상태와 페이지 목록 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "연동 없음/다중 연동 시 connectionId 누락/페이징 파라미터 위반 등"),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 연동"),
            @ApiResponse(responseCode = "404", description = "연동을 찾을 수 없음")
    })
    NotionItemListResponse items(String memberId,
                                 @Parameter(description = "연동 ID(생략 시 단일 연동 자동 해석)") String connectionId,
                                 @Parameter(description = "페이지 번호(0부터)") int page,
                                 @Parameter(description = "페이지 크기(1~200)") int size);
}
