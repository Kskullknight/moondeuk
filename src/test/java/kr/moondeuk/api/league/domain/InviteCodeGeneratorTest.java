package kr.moondeuk.api.league.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

// 초대 코드(리그 v3): 대문자·숫자 6자리, 0·O·1·I 제외, 겹치면 다시 뽑는다.
class InviteCodeGeneratorTest {

    @Nested
    class 생성 {
        @Test
        void 여섯_자리이고_헷갈리는_문자를_쓰지_않는다() {
            // given
            InviteCodeGenerator generator = new InviteCodeGenerator(new Random(42));

            // when
            List<String> codes = new ArrayList<>();
            for (int i = 0; i < 500; i++) {
                codes.add(generator.next());
            }

            // then
            assertThat(codes).allSatisfy(code -> {
                assertThat(code).hasSize(6).matches("[A-Z2-9]{6}");
                assertThat(code).doesNotContain("0", "O", "1", "I");
            });
            assertThat(InviteCodeGenerator.ALPHABET).hasSize(32);
        }
    }

    @Nested
    class 충돌_재시도 {
        @Test
        void 이미_쓰인_코드면_다시_뽑아_안_쓰인_코드를_준다() {
            // given — 같은 시드로 먼저 뽑을 두 코드를 "이미 쓰임"으로 둔다
            InviteCodeGenerator preview = new InviteCodeGenerator(new Random(7));
            String first = preview.next();
            String second = preview.next();
            String third = preview.next();
            Set<String> taken = Set.of(first, second);

            // when
            String issued = new InviteCodeGenerator(new Random(7)).issue(taken::contains);

            // then
            assertThat(issued).isEqualTo(third);
        }

        @Test
        void 열_번_모두_겹치면_예외() {
            // given
            InviteCodeGenerator generator = new InviteCodeGenerator(new Random(1));

            // when & then
            assertThatThrownBy(() -> generator.issue(code -> true)).isInstanceOf(IllegalStateException.class);
        }
    }

    @Nested
    class 정규화 {
        @Test
        void 앞뒤_공백을_지우고_대문자로_바꾼다() {
            // when & then
            assertThat(InviteCodeGenerator.normalize("  abc23x ")).isEqualTo("ABC23X");
            assertThat(InviteCodeGenerator.normalize(null)).isEmpty();
        }
    }
}
