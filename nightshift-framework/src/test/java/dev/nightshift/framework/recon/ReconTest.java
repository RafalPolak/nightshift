package dev.nightshift.framework.recon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.ItemStreamReader;

/** The merge join and the tolerances on their own, without a database. */
class ReconTest {

    private static final class ListSource implements ItemStreamReader<Integer> {

        private final List<Integer> items;
        private int position;
        private boolean closed;

        private ListSource(Integer... items) {
            this.items = List.of(items);
        }

        @Override
        public void open(ExecutionContext context) {
            position = 0;
        }

        @Override
        public @Nullable Integer read() {
            return position < items.size() ? items.get(position++) : null;
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    private static MergeJoinItemReader<Integer, Integer, Integer> reader(ListSource left, ListSource right) {
        return new MergeJoinItemReader<>(left, Function.identity(), right, Function.identity());
    }

    private static List<String> readAll(MergeJoinItemReader<Integer, Integer, Integer> reader) throws Exception {
        List<String> pairs = new ArrayList<>();
        for (KeyedPair<Integer, Integer, Integer> pair = reader.read(); pair != null; pair = reader.read()) {
            pairs.add(pair.key() + ":" + pair.left() + "," + pair.right());
        }
        return pairs;
    }

    @Test
    void pairsUpBothSidesInKeyOrder() throws Exception {
        MergeJoinItemReader<Integer, Integer, Integer> reader =
                reader(new ListSource(1, 3, 4, 7), new ListSource(2, 3, 5, 6));
        reader.open(new ExecutionContext());

        assertThat(readAll(reader))
                .containsExactly("1:1,null", "2:null,2", "3:3,3", "4:4,null", "5:null,5", "6:null,6", "7:7,null");
    }

    @Test
    void handlesEmptySides() throws Exception {
        MergeJoinItemReader<Integer, Integer, Integer> onlyLeft = reader(new ListSource(1, 2), new ListSource());
        MergeJoinItemReader<Integer, Integer, Integer> onlyRight = reader(new ListSource(), new ListSource(1, 2));
        MergeJoinItemReader<Integer, Integer, Integer> nothing = reader(new ListSource(), new ListSource());
        onlyLeft.open(new ExecutionContext());
        onlyRight.open(new ExecutionContext());
        nothing.open(new ExecutionContext());

        assertThat(readAll(onlyLeft)).containsExactly("1:1,null", "2:2,null");
        assertThat(readAll(onlyRight)).containsExactly("1:null,1", "2:null,2");
        assertThat(readAll(nothing)).isEmpty();
    }

    @Test
    void continuesAtEveryPossibleCheckpoint() throws Exception {
        for (int done = 0; done <= 6; done++) {
            ExecutionContext checkpoint = new ExecutionContext();
            MergeJoinItemReader<Integer, Integer, Integer> first =
                    reader(new ListSource(1, 2, 4), new ListSource(2, 3, 5));
            first.open(checkpoint);
            for (int i = 0; i < done; i++) {
                first.read();
            }
            first.update(checkpoint);

            MergeJoinItemReader<Integer, Integer, Integer> second =
                    reader(new ListSource(1, 2, 4), new ListSource(2, 3, 5));
            second.open(checkpoint);

            assertThat(readAll(second))
                    .isEqualTo(List.of("1:1,null", "2:2,2", "3:null,3", "4:4,null", "5:null,5")
                            .subList(Math.min(done, 5), 5));
        }
    }

    @Test
    void refusesUnsortedAndRepeatedKeys() {
        MergeJoinItemReader<Integer, Integer, Integer> unsorted = reader(new ListSource(2, 1), new ListSource());
        MergeJoinItemReader<Integer, Integer, Integer> repeated = reader(new ListSource(), new ListSource(1, 1));
        unsorted.open(new ExecutionContext());
        repeated.open(new ExecutionContext());

        assertThatThrownBy(() -> readAll(unsorted))
                .hasMessageContaining("left source")
                .hasMessageContaining("1 follows 2");
        assertThatThrownBy(() -> readAll(repeated))
                .hasMessageContaining("right source")
                .hasMessageContaining("1 follows 1");
    }

    @Test
    void closesBothSources() {
        ListSource left = new ListSource();
        ListSource right = new ListSource();

        reader(left, right).close();

        assertThat(left.closed).isTrue();
        assertThat(right.closed).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
        "100, 100.50, true",
        "100, 99.50, true",
        "100, 100.51, false",
        "100, 99.49, false",
        "-100, -100.50, true",
    })
    void absoluteToleranceIncludesItsLimit(BigDecimal expected, BigDecimal actual, boolean accepted) {
        assertThat(Tolerance.absolute(new BigDecimal("0.5")).accepts(expected, actual))
                .isEqualTo(accepted);
    }

    @ParameterizedTest
    @CsvSource({
        "200, 204, true",
        "200, 196, true",
        "200, 204.01, false",
        "-200, -204, true",
        "0, 0, true",
        "0, 1, false"
    })
    void percentToleranceIsMeasuredAgainstTheExpectedAmount(BigDecimal expected, BigDecimal actual, boolean accepted) {
        assertThat(Tolerance.percent(new BigDecimal("2")).accepts(expected, actual))
                .isEqualTo(accepted);
    }

    @Test
    void exactToleranceIgnoresTrailingZerosOnly() {
        assertThat(Tolerance.exact().accepts(new BigDecimal("1.0"), new BigDecimal("1.00")))
                .isTrue();
        assertThat(Tolerance.exact().accepts(new BigDecimal("1.0"), new BigDecimal("1.01")))
                .isFalse();
        assertThatThrownBy(() -> Tolerance.absolute(new BigDecimal("-1"))).hasMessageContaining("must not be negative");
    }
}
