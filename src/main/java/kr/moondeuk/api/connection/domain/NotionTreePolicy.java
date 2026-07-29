package kr.moondeuk.api.connection.domain;

import org.springframework.stereotype.Component;

import java.util.Optional;

// 노션 트리 배치 규칙(DEV-303).
// 1계층은 워크스페이스 직속 항목뿐이다 — 페이지는 parent가 workspace인 것,
// 데이터베이스는 그 데이터베이스의 parent가 workspace인 것.
// 블록에 중첩된 항목(parent가 block_id)과 앞으로 늘어날 parent 타입은 올릴 자리가 없어 뺀다.
// 실제 계층상 2계층이지만 그 하위 페이지는 3계층이라, 최대 2계층 표시 정책에서
// 어차피 대상이 아니므로 추가로 사라지는 표시 대상은 없다.
// 노션 데이터베이스의 행 페이지는 본문이 학습 자료인 경우가 많아 제외하지 않고
// 소속 데이터베이스의 자식으로 붙인다.
@Component
public class NotionTreePolicy {

    // 트리에서의 자리. parentId가 null이면 1계층이다.
    public record Placement(String parentId) {

        private static final Placement ROOT = new Placement(null);
    }

    // 휴지통·보관된 항목은 사용자가 치운 것이므로 학습 소스 후보에서 뺀다
    public boolean isDiscarded(boolean inTrash, boolean archived) {
        return inTrash || archived;
    }

    // 비어 있으면 목록에서 제외한다는 뜻이다
    public Optional<Placement> placePage(NotionParent parent) {
        return switch (parent.type()) {
            case "workspace" -> Optional.of(Placement.ROOT);
            case "page_id" -> Optional.of(new Placement(parent.pageId()));
            // 행 페이지는 소속 데이터베이스의 자식으로 붙인다.
            // database_id는 2025-09-03 이전 형태이지만 행을 잃지 않도록 같이 받는다.
            case "data_source_id", "database_id" -> Optional.of(new Placement(parent.databaseId()));
            default -> Optional.empty();
        };
    }

    // 데이터베이스는 워크스페이스나 페이지 아래에만 놓을 수 있다
    public Optional<Placement> placeDatabase(NotionParent parent) {
        return switch (parent.type()) {
            case "workspace" -> Optional.of(Placement.ROOT);
            case "page_id" -> Optional.of(new Placement(parent.pageId()));
            default -> Optional.empty();
        };
    }
}
