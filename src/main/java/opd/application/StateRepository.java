package opd.application;

import java.util.Objects;
import opd.domain.model.AppState;

public interface StateRepository {
    LoadResult load();

    void save(AppState state);

    record LoadResult(AppState state, String notice) {
        public LoadResult {
            Objects.requireNonNull(state, "state");
        }
    }
}
