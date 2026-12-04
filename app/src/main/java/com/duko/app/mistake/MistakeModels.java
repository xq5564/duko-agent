package com.duko.app.mistake;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Immutable data models and enums for the Duko Android Mistake Book.
 * Pure Java 17 (no Android SDK dependency) so core logic & tests run on standard JVM.
 */
public final class MistakeModels {

    private MistakeModels() {}

    public enum ParseStatus {
        PENDING,
        PARSING,
        READY,
        FAILED;

        public static ParseStatus fromString(String value) {
            if (value == null || value.isEmpty()) return PENDING;
            try {
                return ParseStatus.valueOf(value.trim().toUpperCase(Locale.US));
            } catch (IllegalArgumentException ignored) {
                return PENDING;
            }
        }
    }

    public enum ErrorReason {
        CONCEPT_GAP("概念盲区"),
        LOGIC_STUCK("思路卡壳"),
        MISREAD("审题跳坑"),
        CARELESS("计算粗心");

        private final String label;

        ErrorReason(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }

        public static ErrorReason fromString(String value) {
            if (value == null || value.isEmpty()) return CONCEPT_GAP;
            try {
                return ErrorReason.valueOf(value.trim().toUpperCase(Locale.US));
            } catch (IllegalArgumentException ignored) {
                for (ErrorReason r : values()) {
                    if (r.label.equals(value.trim())) return r;
                }
                return CONCEPT_GAP;
            }
        }
    }

    public enum Confidence {
        HIGH("高自信"),
        MEDIUM("中自信"),
        LOW("低自信");

        private final String label;

        Confidence(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }

        public static Confidence fromString(String value) {
            if (value == null || value.isEmpty()) return MEDIUM;
            try {
                return Confidence.valueOf(value.trim().toUpperCase(Locale.US));
            } catch (IllegalArgumentException ignored) {
                for (Confidence c : values()) {
                    if (c.label.equals(value.trim())) return c;
                }
                return MEDIUM;
            }
        }
    }

    public enum FsrsState {
        NEW(0),
        LEARNING(1),
        REVIEW(2),
        RELEARNING(3);

        private final int value;

        FsrsState(int value) {
            this.value = value;
        }

        public int getValue() {
            return value;
        }

        public static FsrsState fromValue(int value) {
            for (FsrsState state : values()) {
                if (state.value == value) return state;
            }
            return NEW;
        }
    }

    public enum Rating {
        AGAIN(1, "忘了"),
        HARD(2, "勉强"),
        GOOD(3, "掌握"),
        EASY(4, "秒杀");

        private final int value;
        private final String label;

        Rating(int value, String label) {
            this.value = value;
            this.label = label;
        }

        public int getValue() {
            return value;
        }

        public String getLabel() {
            return label;
        }

        public static Rating fromValue(int value) {
            for (Rating rating : values()) {
                if (rating.value == value) return rating;
            }
            return GOOD;
        }
    }

    public static final class ExamGoal {
        public final String id;
        public final String subject;
        public final String examName;
        public final long examDateMillis;
        public final double targetRetention;
        public final long createdAt;

        public ExamGoal(
                String id,
                String subject,
                String examName,
                long examDateMillis,
                double targetRetention,
                long createdAt
        ) {
            this.id = nonNull(id);
            this.subject = nonNull(subject);
            this.examName = nonNull(examName);
            this.examDateMillis = examDateMillis;
            this.targetRetention = targetRetention > 0.0 && targetRetention < 1.0 ? targetRetention : 0.85;
            this.createdAt = createdAt;
        }
    }

    public static final class MistakeCard {
        public final String id;
        public final String examGoalId;
        public final String subject;
        public final List<String> knowledgeTags;
        public final String questionType;
        public final String questionMd;
        public final String answerMd;
        public final String analysisMd;
        public final String questionImagePath;
        public final String sourceImagePath;
        public final ParseStatus parseStatus;
        public final String parseError;
        public final ErrorReason errorReason;
        public final Confidence initialConfidence;
        public final boolean hypercorrectionFlag;
        public final FsrsState fsrsState;
        public final double stability;
        public final double difficulty;
        public final double elapsedDays;
        public final double scheduledDays;
        public final int reps;
        public final int lapses;
        public final long dueAt;
        public final long lastReviewAt;
        public final boolean isArchived;
        public final String duplicateOfId;
        public final long createdAt;
        public final String myThought;

        public MistakeCard(
                String id,
                String examGoalId,
                String subject,
                List<String> knowledgeTags,
                String questionType,
                String questionMd,
                String answerMd,
                String analysisMd,
                String questionImagePath,
                String sourceImagePath,
                ParseStatus parseStatus,
                String parseError,
                ErrorReason errorReason,
                Confidence initialConfidence,
                boolean hypercorrectionFlag,
                FsrsState fsrsState,
                double stability,
                double difficulty,
                double elapsedDays,
                double scheduledDays,
                int reps,
                int lapses,
                long dueAt,
                long lastReviewAt,
                boolean isArchived,
                String duplicateOfId,
                long createdAt
        ) {
            this(id, examGoalId, subject, knowledgeTags, questionType,
                    questionMd, answerMd, analysisMd, questionImagePath, sourceImagePath,
                    parseStatus, parseError, errorReason, initialConfidence, hypercorrectionFlag,
                    fsrsState, stability, difficulty, elapsedDays, scheduledDays,
                    reps, lapses, dueAt, lastReviewAt, isArchived, duplicateOfId, createdAt, "");
        }

        public MistakeCard(
                String id,
                String examGoalId,
                String subject,
                List<String> knowledgeTags,
                String questionType,
                String questionMd,
                String answerMd,
                String analysisMd,
                String questionImagePath,
                String sourceImagePath,
                ParseStatus parseStatus,
                String parseError,
                ErrorReason errorReason,
                Confidence initialConfidence,
                boolean hypercorrectionFlag,
                FsrsState fsrsState,
                double stability,
                double difficulty,
                double elapsedDays,
                double scheduledDays,
                int reps,
                int lapses,
                long dueAt,
                long lastReviewAt,
                boolean isArchived,
                String duplicateOfId,
                long createdAt,
                String myThought
        ) {
            this.id = nonNull(id);
            this.examGoalId = emptyToNull(examGoalId);
            this.subject = nonNull(subject);
            this.knowledgeTags = freezeList(knowledgeTags);
            this.questionType = nonNull(questionType);
            this.questionMd = nonNull(questionMd);
            this.answerMd = nonNull(answerMd);
            this.analysisMd = nonNull(analysisMd);
            this.questionImagePath = emptyToNull(questionImagePath);
            this.sourceImagePath = emptyToNull(sourceImagePath);
            this.parseStatus = parseStatus != null ? parseStatus : ParseStatus.PENDING;
            this.parseError = emptyToNull(parseError);
            this.errorReason = errorReason != null ? errorReason : ErrorReason.CONCEPT_GAP;
            this.initialConfidence = initialConfidence != null ? initialConfidence : Confidence.MEDIUM;
            this.hypercorrectionFlag = hypercorrectionFlag;
            this.fsrsState = fsrsState != null ? fsrsState : FsrsState.NEW;
            this.stability = Math.max(0.0, stability);
            this.difficulty = difficulty;
            this.elapsedDays = Math.max(0.0, elapsedDays);
            this.scheduledDays = Math.max(0.0, scheduledDays);
            this.reps = Math.max(0, reps);
            this.lapses = Math.max(0, lapses);
            this.dueAt = dueAt;
            this.lastReviewAt = lastReviewAt;
            this.isArchived = isArchived;
            this.duplicateOfId = emptyToNull(duplicateOfId);
            this.createdAt = createdAt;
            this.myThought = nonNull(myThought);
        }

        public static MistakeCard createPending(
                String id,
                String examGoalId,
                String subject,
                String questionMd,
                String questionImagePath,
                String sourceImagePath,
                ErrorReason errorReason,
                Confidence initialConfidence,
                long nowMillis
        ) {
            Confidence conf = initialConfidence != null ? initialConfidence : Confidence.MEDIUM;
            boolean hypercorrection = (conf == Confidence.HIGH);
            return new Builder()
                    .id(id)
                    .examGoalId(examGoalId)
                    .subject(subject)
                    .questionMd(questionMd)
                    .questionImagePath(questionImagePath)
                    .sourceImagePath(sourceImagePath)
                    .parseStatus(ParseStatus.PENDING)
                    .errorReason(errorReason != null ? errorReason : ErrorReason.CONCEPT_GAP)
                    .initialConfidence(conf)
                    .hypercorrectionFlag(hypercorrection)
                    .fsrsState(FsrsState.NEW)
                    .stability(0.0)
                    .difficulty(0.0)
                    .elapsedDays(0.0)
                    .scheduledDays(0.0)
                    .reps(0)
                    .lapses(0)
                    .dueAt(nowMillis)
                    .lastReviewAt(0L)
                    .isArchived(false)
                    .createdAt(nowMillis)
                    .build();
        }

        public Builder toBuilder() {
            return new Builder()
                    .id(id)
                    .examGoalId(examGoalId)
                    .subject(subject)
                    .knowledgeTags(knowledgeTags)
                    .questionType(questionType)
                    .questionMd(questionMd)
                    .answerMd(answerMd)
                    .analysisMd(analysisMd)
                    .questionImagePath(questionImagePath)
                    .sourceImagePath(sourceImagePath)
                    .parseStatus(parseStatus)
                    .parseError(parseError)
                    .errorReason(errorReason)
                    .initialConfidence(initialConfidence)
                    .hypercorrectionFlag(hypercorrectionFlag)
                    .fsrsState(fsrsState)
                    .stability(stability)
                    .difficulty(difficulty)
                    .elapsedDays(elapsedDays)
                    .scheduledDays(scheduledDays)
                    .reps(reps)
                    .lapses(lapses)
                    .dueAt(dueAt)
                    .lastReviewAt(lastReviewAt)
                    .isArchived(isArchived)
                    .duplicateOfId(duplicateOfId)
                    .createdAt(createdAt)
                    .myThought(myThought);
        }

        public static final class Builder {
            private String id = "";
            private String examGoalId;
            private String subject = "";
            private List<String> knowledgeTags = Collections.emptyList();
            private String questionType = "";
            private String questionMd = "";
            private String answerMd = "";
            private String analysisMd = "";
            private String questionImagePath;
            private String sourceImagePath;
            private ParseStatus parseStatus = ParseStatus.PENDING;
            private String parseError;
            private ErrorReason errorReason = ErrorReason.CONCEPT_GAP;
            private Confidence initialConfidence = Confidence.MEDIUM;
            private boolean hypercorrectionFlag;
            private FsrsState fsrsState = FsrsState.NEW;
            private double stability;
            private double difficulty;
            private double elapsedDays;
            private double scheduledDays;
            private int reps;
            private int lapses;
            private long dueAt;
            private long lastReviewAt;
            private boolean isArchived;
            private String duplicateOfId;
            private long createdAt;
            private String myThought = "";

            public Builder id(String v) { this.id = v; return this; }
            public Builder examGoalId(String v) { this.examGoalId = v; return this; }
            public Builder subject(String v) { this.subject = v; return this; }
            public Builder knowledgeTags(List<String> v) { this.knowledgeTags = v; return this; }
            public Builder questionType(String v) { this.questionType = v; return this; }
            public Builder questionMd(String v) { this.questionMd = v; return this; }
            public Builder answerMd(String v) { this.answerMd = v; return this; }
            public Builder analysisMd(String v) { this.analysisMd = v; return this; }
            public Builder questionImagePath(String v) { this.questionImagePath = v; return this; }
            public Builder sourceImagePath(String v) { this.sourceImagePath = v; return this; }
            public Builder parseStatus(ParseStatus v) { this.parseStatus = v; return this; }
            public Builder parseError(String v) { this.parseError = v; return this; }
            public Builder errorReason(ErrorReason v) { this.errorReason = v; return this; }
            public Builder initialConfidence(Confidence v) { this.initialConfidence = v; return this; }
            public Builder hypercorrectionFlag(boolean v) { this.hypercorrectionFlag = v; return this; }
            public Builder fsrsState(FsrsState v) { this.fsrsState = v; return this; }
            public Builder stability(double v) { this.stability = v; return this; }
            public Builder difficulty(double v) { this.difficulty = v; return this; }
            public Builder elapsedDays(double v) { this.elapsedDays = v; return this; }
            public Builder scheduledDays(double v) { this.scheduledDays = v; return this; }
            public Builder reps(int v) { this.reps = v; return this; }
            public Builder lapses(int v) { this.lapses = v; return this; }
            public Builder dueAt(long v) { this.dueAt = v; return this; }
            public Builder lastReviewAt(long v) { this.lastReviewAt = v; return this; }
            public Builder isArchived(boolean v) { this.isArchived = v; return this; }
            public Builder duplicateOfId(String v) { this.duplicateOfId = v; return this; }
            public Builder createdAt(long v) { this.createdAt = v; return this; }
            public Builder myThought(String v) { this.myThought = v; return this; }

            public MistakeCard build() {
                return new MistakeCard(
                        id, examGoalId, subject, knowledgeTags, questionType,
                        questionMd, answerMd, analysisMd, questionImagePath, sourceImagePath,
                        parseStatus, parseError, errorReason, initialConfidence, hypercorrectionFlag,
                        fsrsState, stability, difficulty, elapsedDays, scheduledDays,
                        reps, lapses, dueAt, lastReviewAt, isArchived, duplicateOfId, createdAt, myThought
                );
            }
        }
    }

    public static final class MistakeVariant {
        public final String id;
        public final String cardId;
        public final String variantQuestionMd;
        public final String variantAnswerMd;
        public final String variantAnalysisMd;
        public final boolean verifiedBySandbox;
        public final boolean isReported;
        public final boolean isUsed;
        public final long createdAt;

        public MistakeVariant(
                String id,
                String cardId,
                String variantQuestionMd,
                String variantAnswerMd,
                String variantAnalysisMd,
                boolean verifiedBySandbox,
                boolean isReported,
                boolean isUsed,
                long createdAt
        ) {
            this.id = nonNull(id);
            this.cardId = nonNull(cardId);
            this.variantQuestionMd = nonNull(variantQuestionMd);
            this.variantAnswerMd = nonNull(variantAnswerMd);
            this.variantAnalysisMd = nonNull(variantAnalysisMd);
            this.verifiedBySandbox = verifiedBySandbox;
            this.isReported = isReported;
            this.isUsed = isUsed;
            this.createdAt = createdAt;
        }
    }

    public static final class MistakeReviewLog {
        public final String id;
        public final String cardId;
        public final Rating rating;
        public final boolean isVariantPractice;
        public final String usedVariantId;
        public final double retrievabilityAtReview;
        public final double stabilityBefore;
        public final double stabilityAfter;
        public final double difficultyAfter;
        public final double scheduledDays;
        public final long reviewDurationMs;
        public final long reviewedAt;

        public MistakeReviewLog(
                String id,
                String cardId,
                Rating rating,
                boolean isVariantPractice,
                String usedVariantId,
                double retrievabilityAtReview,
                double stabilityBefore,
                double stabilityAfter,
                double difficultyAfter,
                double scheduledDays,
                long reviewDurationMs,
                long reviewedAt
        ) {
            this.id = nonNull(id);
            this.cardId = nonNull(cardId);
            this.rating = rating != null ? rating : Rating.GOOD;
            this.isVariantPractice = isVariantPractice;
            this.usedVariantId = emptyToNull(usedVariantId);
            this.retrievabilityAtReview = retrievabilityAtReview;
            this.stabilityBefore = stabilityBefore;
            this.stabilityAfter = stabilityAfter;
            this.difficultyAfter = difficultyAfter;
            this.scheduledDays = scheduledDays;
            this.reviewDurationMs = Math.max(0L, reviewDurationMs);
            this.reviewedAt = reviewedAt;
        }
    }

    public static final class MistakeStats {
        public final int dueCount;
        public final int totalCount;
        public final double avgRetrievability;
        public final Map<String, Double> subjectMastery;
        public final List<String> weakTags;
        public final int hypercorrectionCount;

        public MistakeStats(
                int dueCount,
                int totalCount,
                double avgRetrievability,
                Map<String, Double> subjectMastery,
                List<String> weakTags,
                int hypercorrectionCount
        ) {
            this.dueCount = Math.max(0, dueCount);
            this.totalCount = Math.max(0, totalCount);
            this.avgRetrievability = avgRetrievability;
            this.subjectMastery = subjectMastery == null
                    ? Collections.emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(subjectMastery));
            this.weakTags = freezeList(weakTags);
            this.hypercorrectionCount = Math.max(0, hypercorrectionCount);
        }
    }

    public static final class BacklogSplit {
        public final boolean isOverloaded;
        public final int totalDue;
        public final List<MistakeCard> coreRescueCards;
        public final List<MistakeCard> deferredCards;

        public BacklogSplit(
                boolean isOverloaded,
                int totalDue,
                List<MistakeCard> coreRescueCards,
                List<MistakeCard> deferredCards
        ) {
            this.isOverloaded = isOverloaded;
            this.totalDue = Math.max(0, totalDue);
            this.coreRescueCards = coreRescueCards == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(coreRescueCards));
            this.deferredCards = deferredCards == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(deferredCards));
        }
    }

    public static final class SimilarCardMatch {
        public final MistakeCard card;
        public final double similarity;

        public SimilarCardMatch(MistakeCard card, double similarity) {
            this.card = card;
            this.similarity = similarity;
        }
    }

    public static final class ExamRiskItem {
        public final MistakeCard card;
        public final double predictedRetrievability;

        public ExamRiskItem(MistakeCard card, double predictedRetrievability) {
            this.card = card;
            this.predictedRetrievability = predictedRetrievability;
        }
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    private static String emptyToNull(String s) {
        return (s == null || s.trim().isEmpty()) ? null : s;
    }

    private static List<String> freezeList(List<String> list) {
        if (list == null || list.isEmpty()) return Collections.emptyList();
        List<String> cleaned = new ArrayList<>(list.size());
        for (String item : list) {
            if (item != null) {
                String trimmed = item.trim();
                if (!trimmed.isEmpty() && !cleaned.contains(trimmed)) {
                    cleaned.add(trimmed);
                }
            }
        }
        return Collections.unmodifiableList(cleaned);
    }
}
