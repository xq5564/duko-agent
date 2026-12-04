package com.duko.app.mistake;

import com.duko.app.mistake.MistakeModels.FsrsState;
import com.duko.app.mistake.MistakeModels.MistakeCard;
import com.duko.app.mistake.MistakeModels.MistakeReviewLog;
import com.duko.app.mistake.MistakeModels.Rating;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Pure Java FSRS-5 spaced repetition engine (19 standard weights w[0..18]).
 *
 * Formulas follow FSRS-5 specification:
 * - Decay = -0.5, Factor = 19/81
 * - R(t, S) = (1 + FACTOR * t / S)^DECAY
 * - S0(G) = w[G-1], with Hypercorrection S0 reduction (x0.65, floor 0.4d) on initial review
 * - D0(G) = clamp(w[4] - exp(w[5] * (G - 1)) + 1, 1, 10)
 * - D'(D, G) = clamp(w[7] * D0(4) + (1 - w[7]) * (D - w[6]*(G-3)*(10-D)/9), 1, 10)
 * - Same-day short-term stability: S'(S, G) = S * exp(w[17] * (G - 3 + w[18]))
 * - Recall stability: S'_r(D, S, R, G) = S * (exp(w[8]) * (11-D) * S^(-w[9]) * (exp(w[10]*(1-R))-1) * hardPenalty * easyBonus + 1)
 * - Forget stability: S'_f(D, S, R) = min(S, w[11] * D^(-w[12]) * ((S+1)^w[13] - 1) * exp(w[14]*(1-R)))
 */
public final class FsrsEngine {

    public static final double[] DEFAULT_WEIGHTS = new double[]{
            0.40255, 1.18385, 3.173, 15.69105,
            7.1949, 0.5345, 1.4604, 0.0046,
            1.54575, 0.1192, 1.01925,
            1.9395, 0.11, 0.29605, 2.2698,
            0.2315, 2.9898,
            0.51655, 0.6621
    };

    public static final double DECAY = -0.5;
    public static final double FACTOR = 19.0 / 81.0;
    public static final double DEFAULT_REQUEST_RETENTION = 0.9;
    public static final int MAX_INTERVAL_DAYS = 36500;
    public static final double HYPERCORRECTION_S0_MULTIPLIER = 0.65;
    public static final double HYPERCORRECTION_S0_MIN_DAYS = 0.4;
    public static final double MIN_STABILITY = 0.01;
    public static final long MILLIS_PER_DAY = 86_400_000L;
    public static final long MILLIS_PER_MINUTE = 60_000L;

    private static final double LEARNING_AGAIN_DAYS = 5.0 / 1440.0;   // 5 minutes
    private static final double LEARNING_HARD_DAYS = 10.0 / 1440.0;   // 10 minutes
    private static final double RELEARNING_AGAIN_DAYS = 10.0 / 1440.0; // 10 minutes

    private final double[] w;

    public static final class ReviewResult {
        public final MistakeCard updatedCard;
        public final MistakeReviewLog reviewLog;
        public final double intervalDays;
        public final String intervalLabel;

        public ReviewResult(
                MistakeCard updatedCard,
                MistakeReviewLog reviewLog,
                double intervalDays,
                String intervalLabel
        ) {
            this.updatedCard = updatedCard;
            this.reviewLog = reviewLog;
            this.intervalDays = intervalDays;
            this.intervalLabel = intervalLabel;
        }
    }

    public static final class IntervalPreview {
        public final Rating rating;
        public final double intervalDays;
        public final long nextDueAt;
        public final String label;

        public IntervalPreview(Rating rating, double intervalDays, long nextDueAt, String label) {
            this.rating = rating;
            this.intervalDays = intervalDays;
            this.nextDueAt = nextDueAt;
            this.label = label;
        }
    }

    public FsrsEngine() {
        this(DEFAULT_WEIGHTS);
    }

    public FsrsEngine(double[] weights) {
        if (weights == null || weights.length != 19) {
            throw new IllegalArgumentException("FSRS-5 requires exactly 19 weights");
        }
        this.w = weights.clone();
    }

    public double[] getWeights() {
        return w.clone();
    }

    /**
     * FSRS-5 power forgetting curve: R(t, S) = (1 + FACTOR * t / S)^DECAY.
     */
    public double retrievability(double elapsedDays, double stability) {
        if (stability <= 0.0) return 0.0;
        double t = Math.max(0.0, elapsedDays);
        return Math.pow(1.0 + FACTOR * t / stability, DECAY);
    }

    /**
     * Predicts retrievability of a card at an arbitrary future (or current) timestamp
     * WITHOUT mutating the card.
     */
    public double predictRetrievabilityAt(MistakeCard card, long targetMillis) {
        if (card == null) return 0.0;
        if (card.fsrsState == FsrsState.NEW || card.stability <= 0.0 || card.lastReviewAt <= 0L) {
            return 0.0;
        }
        double elapsed = Math.max(0.0, (double) (targetMillis - card.lastReviewAt) / MILLIS_PER_DAY);
        return retrievability(elapsed, card.stability);
    }

    public ReviewResult review(
            MistakeCard card,
            Rating rating,
            long nowMillis,
            double requestRetention
    ) {
        return review(card, rating, nowMillis, requestRetention, false, null, 0L);
    }

    public ReviewResult review(
            MistakeCard card,
            Rating rating,
            long nowMillis,
            double requestRetention,
            boolean isVariantPractice,
            String usedVariantId,
            long reviewDurationMs
    ) {
        if (card == null) throw new IllegalArgumentException("card must not be null");
        if (rating == null) throw new IllegalArgumentException("rating must not be null");

        double retention = sanitizeRetention(requestRetention);
        double stabilityBefore = card.stability;
        double elapsedDays = (card.lastReviewAt > 0L && card.fsrsState != FsrsState.NEW)
                ? Math.max(0.0, (double) (nowMillis - card.lastReviewAt) / MILLIS_PER_DAY)
                : 0.0;
        double retrievabilityAtReview = (card.fsrsState == FsrsState.NEW || card.stability <= 0.0)
                ? 0.0
                : retrievability(elapsedDays, card.stability);

        FsrsState nextState;
        double nextStability;
        double nextDifficulty;
        double scheduledDays;
        int nextLapses = card.lapses;
        int nextReps = card.reps + 1;

        if (card.fsrsState == FsrsState.NEW || card.reps == 0) {
            nextDifficulty = initDifficulty(rating.getValue());
            nextStability = initStability(rating.getValue(), card.hypercorrectionFlag);

            switch (rating) {
                case AGAIN:
                    nextState = FsrsState.LEARNING;
                    scheduledDays = LEARNING_AGAIN_DAYS;
                    break;
                case HARD:
                    nextState = FsrsState.LEARNING;
                    scheduledDays = LEARNING_HARD_DAYS;
                    break;
                case GOOD:
                    nextState = FsrsState.REVIEW;
                    scheduledDays = nextIntervalDays(nextStability, retention);
                    break;
                case EASY:
                default:
                    nextState = FsrsState.REVIEW;
                    double goodS = initStability(Rating.GOOD.getValue(), card.hypercorrectionFlag);
                    double goodI = nextIntervalDays(goodS, retention);
                    double easyI = nextIntervalDays(nextStability, retention);
                    scheduledDays = Math.max(easyI, goodI + 1.0);
                    break;
            }
        } else if (card.fsrsState == FsrsState.LEARNING || card.fsrsState == FsrsState.RELEARNING) {
            nextDifficulty = nextDifficulty(card.difficulty, rating.getValue());
            if (elapsedDays < 1.0) {
                nextStability = shortTermStability(card.stability, rating.getValue());
            } else {
                nextStability = (rating == Rating.AGAIN)
                        ? nextForgetStability(nextDifficulty, card.stability, retrievabilityAtReview)
                        : nextRecallStability(nextDifficulty, card.stability, retrievabilityAtReview, rating.getValue());
            }

            switch (rating) {
                case AGAIN:
                    nextState = card.fsrsState;
                    scheduledDays = LEARNING_AGAIN_DAYS;
                    break;
                case HARD:
                    nextState = card.fsrsState;
                    scheduledDays = LEARNING_HARD_DAYS;
                    break;
                case GOOD:
                    nextState = FsrsState.REVIEW;
                    scheduledDays = nextIntervalDays(nextStability, retention);
                    break;
                case EASY:
                default:
                    nextState = FsrsState.REVIEW;
                    double goodS = (elapsedDays < 1.0)
                            ? shortTermStability(card.stability, Rating.GOOD.getValue())
                            : nextRecallStability(
                                    nextDifficulty(card.difficulty, Rating.GOOD.getValue()),
                                    card.stability,
                                    retrievabilityAtReview,
                                    Rating.GOOD.getValue()
                            );
                    double goodI = nextIntervalDays(goodS, retention);
                    double easyI = nextIntervalDays(nextStability, retention);
                    scheduledDays = Math.max(easyI, goodI + 1.0);
                    break;
            }
        } else {
            // REVIEW state
            nextDifficulty = nextDifficulty(card.difficulty, rating.getValue());
            if (rating == Rating.AGAIN) {
                nextLapses = card.lapses + 1;
                nextState = FsrsState.RELEARNING;
                nextStability = (elapsedDays < 1.0)
                        ? Math.min(card.stability, shortTermStability(card.stability, Rating.AGAIN.getValue()))
                        : nextForgetStability(nextDifficulty, card.stability, retrievabilityAtReview);
                scheduledDays = RELEARNING_AGAIN_DAYS;
            } else {
                nextState = FsrsState.REVIEW;
                if (elapsedDays < 1.0) {
                    nextStability = shortTermStability(card.stability, rating.getValue());
                } else {
                    nextStability = nextRecallStability(
                            nextDifficulty, card.stability, retrievabilityAtReview, rating.getValue()
                    );
                }

                // Compute monotonic intervals for HARD <= GOOD <= EASY
                double hardS = computeReviewRecallStability(card, Rating.HARD, elapsedDays, retrievabilityAtReview);
                double goodS = computeReviewRecallStability(card, Rating.GOOD, elapsedDays, retrievabilityAtReview);
                double easyS = computeReviewRecallStability(card, Rating.EASY, elapsedDays, retrievabilityAtReview);

                double hardI = nextIntervalDays(hardS, retention);
                double goodI = Math.max(nextIntervalDays(goodS, retention), hardI);
                double easyI = Math.max(nextIntervalDays(easyS, retention), goodI + 1.0);

                if (rating == Rating.HARD) {
                    scheduledDays = hardI;
                } else if (rating == Rating.GOOD) {
                    scheduledDays = goodI;
                } else {
                    scheduledDays = easyI;
                }
            }
        }

        nextStability = Math.max(MIN_STABILITY, nextStability);
        long nextDueAt = nowMillis + Math.round(scheduledDays * MILLIS_PER_DAY);

        MistakeCard updated = card.toBuilder()
                .fsrsState(nextState)
                .stability(nextStability)
                .difficulty(nextDifficulty)
                .elapsedDays(elapsedDays)
                .scheduledDays(scheduledDays)
                .reps(nextReps)
                .lapses(nextLapses)
                .dueAt(nextDueAt)
                .lastReviewAt(nowMillis)
                .build();

        MistakeReviewLog log = new MistakeReviewLog(
                UUID.randomUUID().toString(),
                card.id,
                rating,
                isVariantPractice,
                usedVariantId,
                retrievabilityAtReview,
                stabilityBefore,
                nextStability,
                nextDifficulty,
                scheduledDays,
                reviewDurationMs,
                nowMillis
        );

        return new ReviewResult(updated, log, scheduledDays, formatInterval(scheduledDays));
    }

    public Map<Rating, IntervalPreview> previewIntervals(
            MistakeCard card,
            long nowMillis,
            double requestRetention
    ) {
        Map<Rating, IntervalPreview> previews = new EnumMap<>(Rating.class);
        for (Rating rating : Rating.values()) {
            ReviewResult result = review(card, rating, nowMillis, requestRetention);
            previews.put(rating, new IntervalPreview(
                    rating,
                    result.intervalDays,
                    result.updatedCard.dueAt,
                    result.intervalLabel
            ));
        }
        return previews;
    }

    public static String formatInterval(double days) {
        if (days <= 0.0) return "现在";
        if (days < 1.0) {
            long minutes = Math.max(1L, Math.round(days * 1440.0));
            if (minutes < 60L) {
                return minutes + "分钟";
            }
            long hours = Math.max(1L, Math.round(days * 24.0));
            return hours + "小时";
        }
        long wholeDays = Math.round(days);
        if (wholeDays < 30L) {
            return wholeDays + "天";
        }
        if (wholeDays < 365L) {
            double months = wholeDays / 30.0;
            if (Math.abs(months - Math.rint(months)) < 0.05) {
                return Math.round(months) + "个月";
            }
            return String.format(Locale.US, "%.1f个月", months);
        }
        double years = wholeDays / 365.0;
        if (Math.abs(years - Math.rint(years)) < 0.05) {
            return Math.round(years) + "年";
        }
        return String.format(Locale.US, "%.1f年", years);
    }

    // ---- Internal FSRS-5 math helpers ----

    double initStability(int ratingValue, boolean hypercorrectionFlag) {
        int idx = Math.max(0, Math.min(3, ratingValue - 1));
        double s0 = Math.max(MIN_STABILITY, w[idx]);
        if (hypercorrectionFlag) {
            s0 = Math.max(HYPERCORRECTION_S0_MIN_DAYS, s0 * HYPERCORRECTION_S0_MULTIPLIER);
        }
        return s0;
    }

    double initDifficulty(int ratingValue) {
        double d0 = w[4] - Math.exp(w[5] * (ratingValue - 1)) + 1.0;
        return clampDifficulty(d0);
    }

    double nextDifficulty(double currentD, int ratingValue) {
        double d = currentD > 0.0 ? currentD : initDifficulty(Rating.GOOD.getValue());
        double deltaD = -w[6] * (ratingValue - 3);
        double linearDamped = d + deltaD * (10.0 - d) / 9.0;
        double d0Easy = initDifficulty(Rating.EASY.getValue());
        double meanReverted = w[7] * d0Easy + (1.0 - w[7]) * linearDamped;
        return clampDifficulty(meanReverted);
    }

    double shortTermStability(double currentS, int ratingValue) {
        double s = Math.max(MIN_STABILITY, currentS);
        double factor = Math.exp(w[17] * (ratingValue - 3 + w[18]));
        return Math.max(MIN_STABILITY, s * factor);
    }

    double nextRecallStability(double d, double s, double r, int ratingValue) {
        double safeS = Math.max(MIN_STABILITY, s);
        double hardPenalty = (ratingValue == Rating.HARD.getValue()) ? w[15] : 1.0;
        double easyBonus = (ratingValue == Rating.EASY.getValue()) ? w[16] : 1.0;
        double growth = Math.exp(w[8])
                * (11.0 - d)
                * Math.pow(safeS, -w[9])
                * (Math.exp(w[10] * (1.0 - r)) - 1.0)
                * hardPenalty
                * easyBonus;
        return Math.max(MIN_STABILITY, safeS * (growth + 1.0));
    }

    double nextForgetStability(double d, double s, double r) {
        double safeS = Math.max(MIN_STABILITY, s);
        double sf = w[11]
                * Math.pow(d, -w[12])
                * (Math.pow(safeS + 1.0, w[13]) - 1.0)
                * Math.exp(w[14] * (1.0 - r));
        return Math.max(MIN_STABILITY, Math.min(safeS, sf));
    }

    double nextIntervalDays(double stability, double requestRetention) {
        double raw = (stability / FACTOR) * (Math.pow(requestRetention, 1.0 / DECAY) - 1.0);
        long rounded = Math.round(raw);
        return Math.max(1L, Math.min(MAX_INTERVAL_DAYS, rounded));
    }

    private double computeReviewRecallStability(
            MistakeCard card,
            Rating rating,
            double elapsedDays,
            double r
    ) {
        if (elapsedDays < 1.0) {
            return shortTermStability(card.stability, rating.getValue());
        }
        double d = nextDifficulty(card.difficulty, rating.getValue());
        return nextRecallStability(d, card.stability, r, rating.getValue());
    }

    private static double clampDifficulty(double d) {
        return Math.max(1.0, Math.min(10.0, d));
    }

    private static double sanitizeRetention(double retention) {
        if (Double.isNaN(retention) || retention <= 0.0 || retention >= 1.0) {
            return DEFAULT_REQUEST_RETENTION;
        }
        return retention;
    }
}
