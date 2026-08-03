package kr.moondeuk.api.exam.domain;

import java.util.List;

public final class ExamNaming {
    private ExamNaming() {}

    public static String generate(List<String> folderNames) {
        String first = folderNames.getFirst();
        if (folderNames.size() == 1) {
            return first + " 모의고사";
        }
        return first + " 외 " + (folderNames.size() - 1) + "개 모의고사";
    }
}
