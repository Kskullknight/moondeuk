package kr.moondeuk.api.exam.domain;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class FixedShuffler implements Shuffler {
    @Override
    public <T> List<T> shuffle(List<T> items) {
        List<T> copy = new ArrayList<>(items);
        Collections.reverse(copy);
        return copy;
    }
}
