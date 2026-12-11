import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { untilTime } from "./format";

const NOW = new Date("2026-01-01T00:00:00.000Z");
const plus = (ms: number) => new Date(NOW.getTime() + ms).toISOString();
const MIN = 60_000;
const HOUR = 60 * MIN;

describe("untilTime", () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.setSystemTime(NOW);
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  it("returns the unknown marker for an unparseable timestamp", () => {
    expect(untilTime("not-a-date")).toBe("-");
  });

  it("returns the unknown marker for missing input", () => {
    expect(untilTime(null)).toBe("-");
    expect(untilTime("")).toBe("-");
  });

  it("says 곧 for past and near-future times", () => {
    expect(untilTime(plus(-HOUR))).toBe("곧");
    expect(untilTime(plus(20_000))).toBe("곧");
  });

  it("labels minutes", () => {
    expect(untilTime(plus(5 * MIN))).toBe("5분 후");
  });

  it("labels hours with floor", () => {
    expect(untilTime(plus(90 * MIN))).toBe("1시간 후");
  });

  it("labels days with rounding", () => {
    expect(untilTime(plus(72 * HOUR))).toBe("3일 후");
    expect(untilTime(plus(36 * HOUR))).toBe("2일 후");
  });
});
