package kr.moondeuk.api.review.generation.infrastructure.ai.bedrock;

import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.ApiCallAttemptTimeoutException;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.core.exception.SdkClientException;

import java.io.InterruptedIOException;

// Bedrock 호출의 "일시 오류" 판정 — CountTokens 재시도(DEV-552)와 생성 호출 재시도(DEV-576)가 같은 기준을 쓴다.
// 타임아웃은 원인 체인까지 보고 전부 제외한다: 소켓 read 3분·풀 대기 2분을 반복하면 잡이 앱 폴링 상한(5분)을 넘고,
// 입력이 큰 경우 재시도해도 같다. 400(입력 거부)·403·404 는 결정적 실패라 지연만 늘린다.
public final class BedrockTransientErrors {

    private BedrockTransientErrors() {
    }

    // 재시도 대상 5xx·스로틀링·네트워크 오류. 어느 층의 예외든 원인 체인에서 AWS 예외를 찾아 판정한다.
    public static boolean isRetryable(Throwable e) {
        if (isTimeout(e)) {
            return false;
        }
        if (e instanceof AwsServiceException aws) {
            return aws.statusCode() >= 500 || aws.isThrottlingException();
        }
        return e instanceof SdkClientException;
    }

    // API 호출 타임아웃 2종은 SdkClientException 자체이고, 소켓 read·연결·풀 대기 타임아웃은
    // InterruptedIOException(SocketTimeout·ConnectTimeout·ConnectionPoolTimeout)이 원인으로 감싸여 온다.
    public static boolean isTimeout(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof ApiCallTimeoutException || t instanceof ApiCallAttemptTimeoutException
                    || t instanceof InterruptedIOException) {
                return true;
            }
        }
        return false;
    }
}
