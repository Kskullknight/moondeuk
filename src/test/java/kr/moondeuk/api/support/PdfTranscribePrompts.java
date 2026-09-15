package kr.moondeuk.api.support;

import org.springframework.core.io.ClassPathResource;

import kr.moondeuk.api.review.generation.infrastructure.ai.PdfTranscribePromptProvider;

public final class PdfTranscribePrompts {
    private PdfTranscribePrompts() {
    }

    public static PdfTranscribePromptProvider realProvider() {
        return new PdfTranscribePromptProvider(
                new ClassPathResource("prompts/pdf-transcribe-system.st"),
                new ClassPathResource("prompts/pdf-transcribe-user.st"),
                new ClassPathResource("prompts/pdf-transcribe-user-skip-first.st"));
    }
}
