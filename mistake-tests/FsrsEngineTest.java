import com.duko.app.mistake.FsrsEngine;
import com.duko.app.mistake.FsrsEngine.IntervalPreview;
import com.duko.app.mistake.FsrsEngine.ReviewResult;
import com.duko.app.mistake.MistakeModels.BacklogSplit;
import com.duko.app.mistake.MistakeModels.Confidence;
import com.duko.app.mistake.MistakeModels.ErrorReason;
import com.duko.app.mistake.MistakeModels.ExamGoal;
import com.duko.app.mistake.MistakeModels.ExamRiskItem;
import com.duko.app.mistake.MistakeModels.FsrsState;
import com.duko.app.mistake.MistakeModels.MistakeCard;
import com.duko.app.mistake.MistakeModels.Rating;
import com.duko.app.mistake.MistakeModels.SimilarCardMatch;
import com.duko.app.mistake.MistakeScheduler;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Standalone pure-Java unit test suite for FSRS-5 Engine, Hypercorrection,
 * Interleaving, Exam-Aware Sprint, Backlog Split, and Local Deduplication.
 *
 * Compile & run:
 *   javac -d out app/src/main/java/com/duko/app/mistake/MistakeModels.java \
 *     app/src/main/java/com/duko/app/mistake/FsrsEngine.java \
 *     app/src/main/java/com/duko/app/mistake/MistakeScheduler.java \
 *     mistake-tests/FsrsEngineTest.java
 *   java -cp out FsrsEngineTest
 */
public final class FsrsEngineTest {

    private static final long DAY = FsrsEngine.MILLIS_PER_DAY;
    private static int passed = 0;

    public static void main(String[] args) {
        testFsrs5PowerCurveAndWeights();
        testHypercorrectionReducesInitialStability();
        testSameDayShortTermAndLongTermTransitions();
        testPreviewIntervalsMonotonicAndFormatted();
        testInterleavingAvoidsAdjacentOverlap();
        testExamSprintDoesNotMutateDueAt();
        testBacklogSplitAtOver50DueCards();
        testLocalDeduplicationChineseEnglishLatex();

        System.out.println("ALL TESTS PASSED (" + passed + " assertions verified).");
    }

    private static void testFsrs5PowerCurveAndWeights() {
        FsrsEngine engine = new FsrsEngine();
        assertEquals(19, engine.getWeights().length, "FSRS-5 must have 19 weights");

        // R(0, S) == 1.0
        assertNear(1.0, engine.retrievability(0.0, 5.0), 1e-9, "R(0, S) == 1.0");
        // R(S, S) == 0.9 exact FSRS-5 identity
        assertNear(0.9, engine.retrievability(10.0, 10.0), 1e-9, "R(S, S) == 0.9");
        assertNear(0.9, engine.retrievability(3.173, 3.173), 1e-9, "R(w2, w2) == 0.9");
        // Monotonic decay
        double r1 = engine.retrievability(1.0, 5.0);
        double r5 = engine.retrievability(5.0, 5.0);
        double r20 = engine.retrievability(20.0, 5.0);
        assertTrue(r1 > r5 && r5 > r20 && r20 > 0.0, "R(t, S) strictly decreases with t");
    }

    private static void testHypercorrectionReducesInitialStability() {
        FsrsEngine engine = new FsrsEngine();
        long t0 = 1_700_000_000_000L;

        MistakeCard normal = MistakeCard.createPending(
                "c-normal", null, "数学", "求极限", null, null,
                ErrorReason.CONCEPT_GAP, Confidence.MEDIUM, t0
        );
        MistakeCard hyper = MistakeCard.createPending(
                "c-hyper", null, "数学", "求极限", null, null,
                ErrorReason.CONCEPT_GAP, Confidence.HIGH, t0
        );

        assertTrue(!normal.hypercorrectionFlag, "MEDIUM confidence should not set hypercorrectionFlag");
        assertTrue(hyper.hypercorrectionFlag, "HIGH confidence must auto-set hypercorrectionFlag");

        ReviewResult normalGood = engine.review(normal, Rating.GOOD, t0, 0.9);
        ReviewResult hyperGood = engine.review(hyper, Rating.GOOD, t0, 0.9);

        assertNear(3.173, normalGood.updatedCard.stability, 1e-6, "Normal GOOD S0 == w[2]");
        assertNear(3.173 * 0.65, hyperGood.updatedCard.stability, 1e-6, "Hypercorrection GOOD S0 == w[2] * 0.65");
        assertTrue(hyperGood.updatedCard.stability < normalGood.updatedCard.stability,
                "Hypercorrection S0 must be strictly lower");
        assertTrue(hyperGood.intervalDays < normalGood.intervalDays,
                "Hypercorrection card must surface earlier than normal card");

        // Floor check on AGAIN: w[0]=0.40255 * 0.65 = 0.2616 -> clamped to 0.4
        ReviewResult hyperAgain = engine.review(hyper, Rating.AGAIN, t0, 0.9);
        assertNear(0.4, hyperAgain.updatedCard.stability, 1e-6, "Hypercorrection S0 respects 0.4d floor");
    }

    private static void testSameDayShortTermAndLongTermTransitions() {
        FsrsEngine engine = new FsrsEngine();
        long t0 = 1_700_000_000_000L;

        MistakeCard card = MistakeCard.createPending(
                "c-1", null, "物理", "牛顿第二定律", null, null,
                ErrorReason.LOGIC_STUCK, Confidence.LOW, t0
        );

        // 1. First review AGAIN -> LEARNING
        ReviewResult r1 = engine.review(card, Rating.AGAIN, t0, 0.9);
        assertEquals(FsrsState.LEARNING, r1.updatedCard.fsrsState, "NEW + AGAIN -> LEARNING");
        assertEquals(1, r1.updatedCard.reps, "reps == 1");
        assertEquals(0, r1.updatedCard.lapses, "NEW + AGAIN does not increment lapses");

        // 2. Same-day review (15 min later) GOOD -> uses short-term w17/w18 formula and graduates to REVIEW
        long tSameDay = t0 + 15 * FsrsEngine.MILLIS_PER_MINUTE;
        ReviewResult r2 = engine.review(r1.updatedCard, Rating.GOOD, tSameDay, 0.9);
        double expectedShortTermS = r1.updatedCard.stability
                * Math.exp(FsrsEngine.DEFAULT_WEIGHTS[17] * (3 - 3 + FsrsEngine.DEFAULT_WEIGHTS[18]));
        assertNear(expectedShortTermS, r2.updatedCard.stability, 1e-6, "Same-day review uses w17/w18");
        assertEquals(FsrsState.REVIEW, r2.updatedCard.fsrsState, "LEARNING + GOOD -> REVIEW");

        // 3. Long-term review (5 days later) GOOD -> stability grows significantly
        long tLater = tSameDay + 5 * DAY;
        ReviewResult r3 = engine.review(r2.updatedCard, Rating.GOOD, tLater, 0.9);
        assertTrue(r3.updatedCard.stability > r2.updatedCard.stability, "Long-term recall increases stability");
        assertTrue(r3.updatedCard.difficulty >= 1.0 && r3.updatedCard.difficulty <= 10.0, "Difficulty in [1,10]");

        // 4. Long-term lapse (10 days later) AGAIN -> RELEARNING, lapses++, stability drops
        long tLapse = tLater + 10 * DAY;
        ReviewResult r4 = engine.review(r3.updatedCard, Rating.AGAIN, tLapse, 0.9);
        assertEquals(FsrsState.RELEARNING, r4.updatedCard.fsrsState, "REVIEW + AGAIN -> RELEARNING");
        assertEquals(1, r4.updatedCard.lapses, "REVIEW + AGAIN increments lapses");
        assertTrue(r4.updatedCard.stability <= r3.updatedCard.stability, "Lapse reduces stability");
    }

    private static void testPreviewIntervalsMonotonicAndFormatted() {
        FsrsEngine engine = new FsrsEngine();
        long t0 = 1_700_000_000_000L;

        MistakeCard card = MistakeCard.createPending(
                "c-prev", null, "数学", "导数应用", null, null,
                ErrorReason.CARELESS, Confidence.MEDIUM, t0
        );
        Map<Rating, IntervalPreview> previews = engine.previewIntervals(card, t0, 0.9);
        assertEquals(4, previews.size(), "Preview returns all 4 ratings");
        assertTrue(previews.get(Rating.AGAIN).intervalDays <= previews.get(Rating.HARD).intervalDays,
                "AGAIN <= HARD");
        assertTrue(previews.get(Rating.HARD).intervalDays <= previews.get(Rating.GOOD).intervalDays,
                "HARD <= GOOD");
        assertTrue(previews.get(Rating.GOOD).intervalDays < previews.get(Rating.EASY).intervalDays,
                "GOOD < EASY");
        assertEquals("5分钟", previews.get(Rating.AGAIN).label, "AGAIN label");
        assertEquals("10分钟", previews.get(Rating.HARD).label, "HARD label");
        assertTrue(previews.get(Rating.GOOD).label.endsWith("天"), "GOOD label in days");
    }

    private static void testInterleavingAvoidsAdjacentOverlap() {
        long t0 = 1_700_000_000_000L;
        List<MistakeCard> input = Arrays.asList(
                makeCard("a1", "数学", Collections.singletonList("导数"), "选择题", 5.0, t0, t0 + DAY, false, ErrorReason.CONCEPT_GAP),
                makeCard("a2", "数学", Collections.singletonList("导数"), "选择题", 5.0, t0, t0 + DAY, false, ErrorReason.CONCEPT_GAP),
                makeCard("b1", "数学", Collections.singletonList("概率"), "解答题", 5.0, t0, t0 + DAY, false, ErrorReason.LOGIC_STUCK),
                makeCard("b2", "数学", Collections.singletonList("概率"), "解答题", 5.0, t0, t0 + DAY, false, ErrorReason.LOGIC_STUCK),
                makeCard("c1", "数学", Collections.singletonList("立体几何"), "填空题", 5.0, t0, t0 + DAY, false, ErrorReason.MISREAD)
        );

        List<MistakeCard> interleaved = MistakeScheduler.interleave(input);
        assertEquals(input.size(), interleaved.size(), "Interleave preserves all cards");
        for (int i = 1; i < interleaved.size(); i++) {
            MistakeCard prev = interleaved.get(i - 1);
            MistakeCard curr = interleaved.get(i);
            assertTrue(!prev.knowledgeTags.equals(curr.knowledgeTags),
                    "Adjacent cards should not share identical knowledgeTags at index " + i);
            assertTrue(!prev.questionType.equals(curr.questionType),
                    "Adjacent cards should not share identical questionType at index " + i);
        }
    }

    private static void testExamSprintDoesNotMutateDueAt() {
        FsrsEngine engine = new FsrsEngine();
        long now = 1_700_000_000_000L;
        long examDate = now + 10 * DAY;

        // cHighRisk: stability=3d, lastReview=now -> at examDate (+10d), R = (1 + 19/81 * 10/3)^(-0.5) ≈ 0.749 < 0.85
        MistakeCard cHighRisk = makeCard("risk-high", "数学", Collections.singletonList("数列"), "解答题",
                3.0, now, now + 3 * DAY, false, ErrorReason.CONCEPT_GAP);
        // cSafe: stability=100d, lastReview=now -> at examDate (+10d), R ≈ 0.988 >= 0.85 (should be excluded)
        MistakeCard cSafe = makeCard("risk-safe", "数学", Collections.singletonList("集合"), "选择题",
                100.0, now, now + 100 * DAY, false, ErrorReason.CARELESS);
        // cVeryHighRisk: stability=1d -> at examDate (+10d), R ≈ 0.547 < 0.85
        MistakeCard cVeryHighRisk = makeCard("risk-very-high", "数学", Collections.singletonList("函数"), "填空题",
                1.0, now, now + 1 * DAY, true, ErrorReason.LOGIC_STUCK);
        // cOtherSubj: Physics (should be excluded for Math exam goal)
        MistakeCard cOtherSubj = makeCard("other-subj", "物理", Collections.singletonList("力学"), "计算题",
                1.0, now, now + 1 * DAY, false, ErrorReason.CONCEPT_GAP);

        long origDueHigh = cHighRisk.dueAt;
        long origDueVeryHigh = cVeryHighRisk.dueAt;

        ExamGoal goal = new ExamGoal("g1", "数学", "期末考试", examDate, 0.85, now);
        List<ExamRiskItem> queue = MistakeScheduler.buildExamSprintQueue(
                Arrays.asList(cHighRisk, cSafe, cVeryHighRisk, cOtherSubj),
                goal,
                engine,
                30
        );

        assertEquals(2, queue.size(), "Sprint queue includes only at-risk cards in target subject");
        assertEquals("risk-very-high", queue.get(0).card.id, "Highest forgetting risk comes first");
        assertTrue(queue.get(0).predictedRetrievability < queue.get(1).predictedRetrievability,
                "Predicted R reflects actual risk ordering");
        assertEquals(origDueHigh, cHighRisk.dueAt, "Exam Sprint must NEVER mutate dueAt");
        assertEquals(origDueVeryHigh, cVeryHighRisk.dueAt, "Exam Sprint must NEVER mutate dueAt");
    }

    private static void testBacklogSplitAtOver50DueCards() {
        FsrsEngine engine = new FsrsEngine();
        long now = 1_700_000_000_000L;

        // 40 due cards -> not overloaded
        List<MistakeCard> small = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            small.add(makeCard("s-" + i, "数学", Collections.singletonList("tag" + (i % 5)), "选择题",
                    2.0, now - 5 * DAY, now - DAY, false, ErrorReason.CONCEPT_GAP));
        }
        BacklogSplit notOverloaded = MistakeScheduler.splitBacklog(small, engine, now);
        assertTrue(!notOverloaded.isOverloaded, "<= 50 due cards is not overloaded");
        assertEquals(40, notOverloaded.coreRescueCards.size(), "All 40 in coreRescueCards");
        assertEquals(0, notOverloaded.deferredCards.size(), "No deferred cards");

        // 65 due cards -> overloaded (> 50)
        List<MistakeCard> large = new ArrayList<>();
        for (int i = 0; i < 65; i++) {
            boolean hyper = (i < 5); // First 5 are hypercorrection high-priority cards
            double stability = hyper ? 1.0 : (5.0 + i);
            large.add(makeCard("l-" + i, "数学", Collections.singletonList("tag" + (i % 7)), "type" + (i % 3),
                    stability, now - 6 * DAY, now - DAY, hyper, ErrorReason.CONCEPT_GAP));
        }
        BacklogSplit overloaded = MistakeScheduler.splitBacklog(large, engine, now);
        assertTrue(overloaded.isOverloaded, "> 50 due cards triggers backlog split");
        assertEquals(65, overloaded.totalDue, "totalDue == 65");
        assertEquals(25, overloaded.coreRescueCards.size(), "coreRescueCards capped at 25");
        assertEquals(40, overloaded.deferredCards.size(), "deferredCards has remaining 40");

        // All 5 hypercorrection cards must be rescued into coreRescueCards
        int rescuedHyper = 0;
        for (MistakeCard c : overloaded.coreRescueCards) {
            if (c.hypercorrectionFlag) rescuedHyper++;
        }
        assertEquals(5, rescuedHyper, "All 5 hypercorrection cards prioritized into core rescue");
    }

    private static void testLocalDeduplicationChineseEnglishLatex() {
        long now = 1_700_000_000_000L;
        MistakeCard c1 = new MistakeCard.Builder()
                .id("dup-1")
                .subject("数学")
                .questionMd("已知函数 $f(x) = x^2 - 2ax + 1$ 在区间 $[0, 2]$ 上的最小值为 $-3$，求实数 $a$ 的值。")
                .createdAt(now)
                .build();
        MistakeCard c2 = new MistakeCard.Builder()
                .id("dup-2")
                .subject("数学")
                .questionMd("求不定积分 $\\int \\sin(2x) dx$ 的结果。")
                .createdAt(now)
                .build();
        MistakeCard c3 = new MistakeCard.Builder()
                .id("dup-3")
                .subject("物理")
                .questionMd("已知函数 $f(x) = x^2 - 2ax + 1$ 在区间 $[0, 2]$ 上的最小值为 $-3$，求实数 $a$ 的值。")
                .createdAt(now)
                .build();

        String query = "已知函数 $f(x) = x^2 - 2ax + 1$ 在区间 $[0,2]$ 上的最小值是 $-3$，求实数 $a$。";
        List<SimilarCardMatch> matches = MistakeScheduler.findSimilarCards(
                query, "数学", Arrays.asList(c1, c2, c3), 3
        );

        assertEquals(1, matches.size(), "Only matching same-subject card should be returned");
        assertEquals("dup-1", matches.get(0).card.id, "Matched card is dup-1");
        assertTrue(matches.get(0).similarity >= 0.45, "Similarity exceeds 0.45 threshold: " + matches.get(0).similarity);
    }

    private static MistakeCard makeCard(
            String id,
            String subject,
            List<String> tags,
            String questionType,
            double stability,
            long lastReviewAt,
            long dueAt,
            boolean hyper,
            ErrorReason reason
    ) {
        return new MistakeCard.Builder()
                .id(id)
                .subject(subject)
                .knowledgeTags(tags)
                .questionType(questionType)
                .questionMd("Question " + id)
                .errorReason(reason)
                .initialConfidence(hyper ? Confidence.HIGH : Confidence.MEDIUM)
                .hypercorrectionFlag(hyper)
                .fsrsState(FsrsState.REVIEW)
                .stability(stability)
                .difficulty(5.0)
                .reps(2)
                .lastReviewAt(lastReviewAt)
                .dueAt(dueAt)
                .createdAt(lastReviewAt)
                .build();
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAILED: " + msg);
        passed++;
    }

    private static void assertEquals(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("FAILED: " + msg + " | expected=" + expected + ", actual=" + actual);
        }
        passed++;
    }

    private static void assertNear(double expected, double actual, double eps, String msg) {
        if (Math.abs(expected - actual) > eps) {
            throw new AssertionError("FAILED: " + msg + " | expected=" + expected + ", actual=" + actual);
        }
        passed++;
    }
}
