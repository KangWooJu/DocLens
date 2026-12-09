package io.github.kangwooju.doclens.pipeline.global.lookup;

import java.util.AbstractMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** 처음 찾을 때 값을 만들어 기억하는 조회 표, get만 지원하고 빈 값도 기억 */
public final class LazyMap<K, V> extends AbstractMap<K, V> {

    private final Function<K, V> loader;
    private final Map<K, V> values = new HashMap<>();

    /** 키 하나의 값을 만드는 함수로 만든 빈 조회 표 */
    public LazyMap(Function<K, V> loader) {

        this.loader = loader;
    }

    /** 키의 값, 처음 찾는 키면 만들어 기억 */
    @Override
    @SuppressWarnings("unchecked")
    public V get(Object key) {

        K typed = (K) key;

        if (values
                .containsKey(typed)) {
            return values
                    .get(typed);
        }

        V value = loader
                .apply(typed);
        values
                .put(
                        typed,
                        value
                );

        return value;
    }

    /** 지금까지 값을 만든 키 수 */
    public int loaded() {

        return values
                .size();
    }

    /** 전체 목록은 지원하지 않음 */
    @Override
    public Set<Entry<K, V>> entrySet() {

        throw new UnsupportedOperationException("lazy map supports get only");
    }
}
