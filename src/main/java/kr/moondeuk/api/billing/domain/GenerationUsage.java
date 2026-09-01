package kr.moondeuk.api.billing.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.Objects;

// 회원×결제 기간 단위 파일(문서) 생성 누적량. 증가는 리포지토리의 원자적 upsert로만 수행한다
// (여러 생성 잡이 동시에 끝나도 카운트가 유실되지 않도록).
@Entity
@Table(name = "generation_usage")
@IdClass(GenerationUsage.Key.class)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class GenerationUsage {

    @Id
    @Column(name = "member_id")
    private String memberId;

    // 결제 기간 키 = 그 기간의 구독 만료 시각(epoch millis 문자열) — 갱신마다 키가 바뀌어 한도가 리셋된다.
    @Id
    @Column(name = "period_key", length = 32)
    private String periodKey;

    @Column(name = "file_count", nullable = false)
    private int fileCount;

    public static class Key implements Serializable {
        private String memberId;
        private String periodKey;

        protected Key() {
        }

        public Key(String memberId, String periodKey) {
            this.memberId = memberId;
            this.periodKey = periodKey;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Key key)) return false;
            return Objects.equals(memberId, key.memberId)
                    && Objects.equals(periodKey, key.periodKey);
        }

        @Override
        public int hashCode() {
            return Objects.hash(memberId, periodKey);
        }
    }
}
