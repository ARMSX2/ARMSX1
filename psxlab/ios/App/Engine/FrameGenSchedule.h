#pragma once
// Frame generation schedule, decided once per emulated field on the emulation thread: a C++ copy of
// psxlab/app/src/main/java/dev/psxlab/core/FrameGeneration.java (keep the two in step). The pictures
// themselves come from psxlab/app/src/main/cpp/frame_generation.h (CpuFrameGen).
//
// A PS1 game shows a new picture by moving the display start to the buffer it just finished, so a 30 fps game
// moves it every second field. After a new frame arrives the newest picture is held back by up to one game
// frame and the gap since the previous frame is filled with interpolated ones. On a display running at a whole
// multiple of the game rate (120 Hz for 60 fps) every field also gets multiple-1 extra pictures. A game that
// never moves its display start is shown unchanged.
#include <algorithm>
#include <climits>
#include <cmath>
#include <cstdint>
#include <vector>

namespace psxfg {

class Schedule {
public:
    /** Longest gap, in fields, still filled: 15 fps on a 60 Hz game. Longer gaps are pauses, not a frame rate. */
    static constexpr int MaxCadence = 4;

    /** What one field shows: capture (a new game frame for the history), estimate (search motion against the
     *  previous one), reset (forget older history first), generated (in-between times shown in order, 0 =
     *  previous frame, 1 = newest) and real (show the newest picture after them). */
    struct Plan {
        bool capture = false, estimate = false, reset = false, real = true;
        std::vector<float> generated;
    };

    /** Start again: after a pause, fast-forward, a state load or the setting being switched on. */
    void reset() {
        lastKey = NoKey; fieldsSinceMove = 0; recordedGaps = 0; nextGap = 0; slot = 0; total = 1; pictures = 1;
        pendingReset = true; haveFrame = false; interpolating = false;
    }

    /** Fields per game frame, from the gaps seen so far; 1 until two moves have been seen. */
    int cadence() const {
        int best = INT_MAX;
        for (int i = 0; i < recordedGaps; i++) if (gaps[i] <= MaxCadence) best = std::min(best, gaps[i]);
        return best == INT_MAX ? 1 : best;
    }

    /** status: GPUSTAT for this field; multiple: display refreshes per emulated field (1, or 2..4);
     *  limit: most pictures per game frame, counting the real one (2 = one in-between), 0 fills every refresh. */
    Plan next(int status, int displayX, int displayY, int multiple, int limit = 0) {
        multiple = std::clamp(multiple, 1, 4);
        int64_t mode = (uint32_t(status) >> 16) & 0xff;
        int64_t key = (mode << 20) | ((int64_t(displayY) & 511) << 10) | (int64_t(displayX) & 1023);
        bool modeChanged = lastKey != NoKey && (lastKey >> 20) != mode;
        if (modeChanged) { recordedGaps = 0; nextGap = 0; haveFrame = false; pendingReset = true; }
        if (key != lastKey) {
            if (lastKey != NoKey && !modeChanged) record(fieldsSinceMove + 1);
            lastKey = key; fieldsSinceMove = 0;
            bool previous = haveFrame; haveFrame = true;
            bool wasReset = pendingReset; pendingReset = false;
            total = cadence() * multiple; pictures = picturesFor(total, limit); slot = 0;
            interpolating = previous && !wasReset && total > 1;
            return schedule(true, wasReset, multiple);
        }
        fieldsSinceMove++;
        if (!interpolating || slot >= total) return Plan{};
        return schedule(false, false, multiple);
    }

    /** Pictures shown per game frame when the display has `refreshes` for it. */
    static int picturesFor(int refreshes, int limit) { return limit <= 0 ? refreshes : std::min(refreshes, std::max(2, limit)); }

    /** Display refreshes per field: the whole multiple the display runs at, or 1 when it is not one. */
    static int displayMultiple(double displayHz, bool pal) {
        double game = pal ? 50.0 : 59.94;
        if (!std::isfinite(displayHz) || displayHz <= 0) return 1;
        int multiple = int(std::lround(displayHz / game));
        return multiple >= 2 && multiple <= 4 && std::fabs(displayHz - game * multiple) <= 1.5 ? multiple : 1;
    }

private:
    static constexpr int64_t NoKey = INT64_MIN;
    int64_t lastKey = NoKey;
    int fieldsSinceMove = 0;
    int gaps[3] = {0, 0, 0};
    int recordedGaps = 0, nextGap = 0;
    int slot = 0, total = 1, pictures = 1;
    bool pendingReset = true, haveFrame = false, interpolating = false;

    void record(int gap) { gaps[nextGap] = gap; nextGap = (nextGap + 1) % 3; recordedGaps = std::min(3, recordedGaps + 1); }

    Plan schedule(bool capture, bool wasReset, int multiple) {
        Plan plan;
        plan.capture = capture; plan.reset = wasReset;
        if (!interpolating) { slot = total; return plan; }
        plan.estimate = capture; plan.real = false;
        // Fewer pictures than refreshes: each refresh takes the next picture due, so some are shown twice.
        // A repeat before a change must be presented again to hold its refresh; one that ends the field need not.
        int last = -1; size_t kept = 0;
        for (int i = 0; i < multiple; i++) {
            int picture = (++slot * pictures + total - 1) / total;
            if (picture >= pictures) { plan.real = true; slot = total; break; }
            plan.generated.push_back(float(picture) / float(pictures));
            if (picture != last) { last = picture; kept = plan.generated.size(); }
        }
        if (!plan.real) plan.generated.resize(kept);
        return plan;
    }
};

}  // namespace psxfg
