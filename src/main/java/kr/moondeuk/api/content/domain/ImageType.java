package kr.moondeuk.api.content.domain;

// Bedrock Converse ImageFormat과 1:1 대응하는 4종 + OTHER.
// OTHER(SVG 등)는 이관은 하되 LLM 첨부는 하지 않는다 — Bedrock이 받지 못하는 형식이다.
public enum ImageType {
    PNG, JPEG, GIF, WEBP,
    OTHER;

    public boolean isAttachable() {
        return this != OTHER;
    }

    // S3 키 확장자. 축소로 형식이 바뀌면 확장자도 그에 맞춰 바뀐다. OTHER는 형식을 모르므로 bin.
    public String extension() {
        return switch (this) {
            case PNG -> "png";
            case JPEG -> "jpg";
            case GIF -> "gif";
            case WEBP -> "webp";
            case OTHER -> "bin";
        };
    }

    // 형식 판정은 magic bytes 우선 — 확장자가 없거나 실제 바이트와 다른 이미지가 실제로 있다.
    public static ImageType fromMagicBytes(byte[] head) {
        if (head == null) {
            return OTHER;
        }
        if (startsWith(head, 0x89, 'P', 'N', 'G')) {
            return PNG;
        }
        if (startsWith(head, 0xFF, 0xD8, 0xFF)) {
            return JPEG;
        }
        if (startsWith(head, 'G', 'I', 'F', '8')) {
            return GIF;
        }
        // RIFF 컨테이너 + 8~11바이트 'WEBP' (4~7바이트는 크기 필드)
        if (startsWith(head, 'R', 'I', 'F', 'F') && head.length >= 12
                && head[8] == 'W' && head[9] == 'E' && head[10] == 'B' && head[11] == 'P') {
            return WEBP;
        }
        return OTHER;
    }

    private static boolean startsWith(byte[] head, int... signature) {
        if (head.length < signature.length) {
            return false;
        }
        for (int i = 0; i < signature.length; i++) {
            if ((head[i] & 0xFF) != (signature[i] & 0xFF)) {
                return false;
            }
        }
        return true;
    }
}
