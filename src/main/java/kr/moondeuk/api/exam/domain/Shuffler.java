package kr.moondeuk.api.exam.domain;

import java.util.List;

public interface Shuffler {
    <T> List<T> shuffle(List<T> items);
}
