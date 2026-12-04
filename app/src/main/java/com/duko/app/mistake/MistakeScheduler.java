package com.duko.app.mistake;

import com.duko.app.mistake.MistakeModels.BacklogSplit;
import com.duko.app.mistake.MistakeModels.ErrorReason;
import com.duko.app.mistake.MistakeModels.ExamGoal;
import com.duko.app.mistake.MistakeModels.ExamRiskItem;
import com.duko.app.mistake.MistakeModels.MistakeCard;
import com.duko.app.mistake.MistakeModels.SimilarCardMatch;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure Java scheduler for Duko Mistake Book:
 * - Greedy interleaving (avoids adjacent overlapping knowledgeTags or identical questionType)
 * - Exam-Aware Sprint mode (predicts R at examDateMillis without mutating dueAt)
 * - Backlog pressure split (> 50 due cards -> core rescue + deferred)
 * - Local Chinese/English n-gram + token Jaccard deduplication
 */
public final class MistakeScheduler {

    public static final int BACKLOG_OVERLOAD_THRESHOLD = 50;
    public static final int DEFAULT_CORE_RESCUE_SIZE = 25;
    public static final int DEFAULT_SPRINT_DAILY_LIMIT = 30;
    public static final double DEFAULT_DEDUP_THRESHOLD = 0.45;

    private MistakeScheduler() {}

    /**
     * Greedy interleaving reorder: spreads cards so adjacent items minimize shared
     * knowledgeTags and identical questionType while roughly preserving input priority.
     */
    public static List<MistakeCard> interleave(List<MistakeCard> cards) {
        if (cards == null || cards.size() <= 1) {
            return cards == null ? Collections.emptyList() : new ArrayList<>(cards);
        }

        List<MistakeCard> remaining = new ArrayList<>(cards);
        List<MistakeCard> result = new ArrayList<>(cards.size());

        // Start with highest-priority card (index 0)
        result.add(remaining.remove(0));

        while (!remaining.isEmpty()) {
            MistakeCard prev = result.get(result.size() - 1);
            MistakeCard prev2 = result.size() >= 2 ? result.get(result.size() - 2) : null;

            int bestIdx = 0;
            int bestPenalty = Integer.MAX_VALUE;

            for (int i = 0; i < remaining.size(); i++) {
                MistakeCard cand = remaining.get(i);
                int penalty = adjacencyPenalty(prev, cand) * 4;
                if (prev2 != null) {
                    penalty += adjacencyPenalty(prev2, cand);
                }
                if (penalty < bestPenalty) {
                    bestPenalty = penalty;
                    bestIdx = i;
                    if (bestPenalty == 0) {
                        break; // First zero-penalty candidate preserves original priority order
                    }
                }
            }

            result.add(remaining.remove(bestIdx));
        }

        return result;
    }

    /**
     * Exam-Aware Sprint mode:
     * Dynamically predicts R(exam_date) WITHOUT mutating card.dueAt.
     * Selects active cards with predicted R < targetRetention (default 0.85),
     * sorts ascending by predicted R (highest forgetting risk first),
     * caps at dailyLimit, then interleaves.
     */
    public static List<ExamRiskItem> buildExamSprintQueue(
            List<MistakeCard> activeCards,
            ExamGoal examGoal,
            FsrsEngine engine,
            int dailyLimit
    ) {
        if (activeCards == null || activeCards.isEmpty() || examGoal == null) {
            return Collections.emptyList();
        }
        FsrsEngine fsrs = engine != null ? engine : new FsrsEngine();
        double targetR = (examGoal.targetRetention > 0.0 && examGoal.targetRetention < 1.0)
                ? examGoal.targetRetention
                : 0.85;
        int limit = dailyLimit > 0 ? dailyLimit : DEFAULT_SPRINT_DAILY_LIMIT;
        String goalSubject = examGoal.subject != null ? examGoal.subject.trim() : "";

        List<ExamRiskItem> candidates = new ArrayList<>();
        Map<String, Double> riskById = new HashMap<>();

        for (MistakeCard card : activeCards) {
            if (card == null || card.isArchived) continue;
            if (!goalSubject.isEmpty() && !card.subject.isEmpty()
                    && !goalSubject.equalsIgnoreCase(card.subject.trim())) {
                continue;
            }
            double predictedR = fsrs.predictRetrievabilityAt(card, examGoal.examDateMillis);
            if (predictedR < targetR) {
                candidates.add(new ExamRiskItem(card, predictedR));
                riskById.put(card.id, predictedR);
            }
        }

        candidates.sort(Comparator
                .comparingDouble((ExamRiskItem item) -> item.predictedRetrievability)
                .thenComparing((ExamRiskItem item) -> !item.card.hypercorrectionFlag)
                .thenComparingLong(item -> item.card.dueAt));

        if (candidates.size() > limit) {
            candidates = new ArrayList<>(candidates.subList(0, limit));
        }

        List<MistakeCard> cardsOnly = new ArrayList<>(candidates.size());
        for (ExamRiskItem item : candidates) {
            cardsOnly.add(item.card);
        }

        List<MistakeCard> interleaved = interleave(cardsOnly);
        List<ExamRiskItem> finalQueue = new ArrayList<>(interleaved.size());
        for (MistakeCard card : interleaved) {
            Double r = riskById.get(card.id);
            finalQueue.add(new ExamRiskItem(card, r != null ? r : 0.0));
        }
        return finalQueue;
    }

    /**
     * Backlog pressure split:
     * When due count > 50, splits into coreRescueCards (top 25 by lowest current R,
     * hypercorrectionFlag, and frequent errorReason) and deferredCards.
     */
    public static BacklogSplit splitBacklog(
            List<MistakeCard> dueCards,
            FsrsEngine engine,
            long nowMillis
    ) {
        if (dueCards == null || dueCards.isEmpty()) {
            return new BacklogSplit(false, 0, Collections.emptyList(), Collections.emptyList());
        }
        FsrsEngine fsrs = engine != null ? engine : new FsrsEngine();

        if (dueCards.size() <= BACKLOG_OVERLOAD_THRESHOLD) {
            return new BacklogSplit(
                    false,
                    dueCards.size(),
                    interleave(dueCards),
                    Collections.emptyList()
            );
        }

        // Count errorReason frequency across the backlog so recurring error patterns are prioritized
        Map<ErrorReason, Integer> reasonCounts = new EnumMap<>(ErrorReason.class);
        int maxReasonCount = 1;
        for (MistakeCard card : dueCards) {
            if (card == null) continue;
            ErrorReason r = card.errorReason != null ? card.errorReason : ErrorReason.CONCEPT_GAP;
            int count = reasonCounts.getOrDefault(r, 0) + 1;
            reasonCounts.put(r, count);
            if (count > maxReasonCount) maxReasonCount = count;
        }

        final int denom = maxReasonCount;
        Map<String, Double> priorityScore = new HashMap<>(dueCards.size());
        for (MistakeCard card : dueCards) {
            if (card == null) continue;
            double currentR = fsrs.predictRetrievabilityAt(card, nowMillis);
            // Higher score = more urgent to rescue
            double forgettingUrgency = (1.0 - currentR) * 1.0;
            double hyperBonus = card.hypercorrectionFlag ? 0.35 : 0.0;
            ErrorReason r = card.errorReason != null ? card.errorReason : ErrorReason.CONCEPT_GAP;
            double reasonFreqBonus = 0.20 * ((double) reasonCounts.getOrDefault(r, 0) / denom);
            double lapseBonus = Math.min(0.25, card.lapses * 0.05);
            priorityScore.put(card.id, forgettingUrgency + hyperBonus + reasonFreqBonus + lapseBonus);
        }

        List<MistakeCard> sorted = new ArrayList<>(dueCards);
        sorted.sort((a, b) -> {
            double sa = priorityScore.getOrDefault(a.id, 0.0);
            double sb = priorityScore.getOrDefault(b.id, 0.0);
            int cmp = Double.compare(sb, sa); // Descending urgency
            if (cmp != 0) return cmp;
            return Long.compare(a.dueAt, b.dueAt);
        });

        int rescueCount = Math.min(DEFAULT_CORE_RESCUE_SIZE, sorted.size());
        List<MistakeCard> core = interleave(sorted.subList(0, rescueCount));
        List<MistakeCard> deferred = new ArrayList<>(sorted.subList(rescueCount, sorted.size()));

        return new BacklogSplit(true, dueCards.size(), core, deferred);
    }

    /**
     * Local deduplication using normalized Chinese/English n-gram & token Jaccard similarity.
     * Returns topK similar active cards above default threshold (0.45), sorted descending.
     */
    public static List<SimilarCardMatch> findSimilarCards(
            String questionMd,
            String subject,
            List<MistakeCard> existing,
            int topK
    ) {
        return findSimilarCards(questionMd, subject, existing, topK, DEFAULT_DEDUP_THRESHOLD);
    }

    public static List<SimilarCardMatch> findSimilarCards(
            String questionMd,
            String subject,
            List<MistakeCard> existing,
            int topK,
            double threshold
    ) {
        if (questionMd == null || questionMd.trim().isEmpty()
                || existing == null || existing.isEmpty() || topK <= 0) {
            return Collections.emptyList();
        }

        Set<String> queryTokens = extractTokens(questionMd);
        if (queryTokens.isEmpty()) {
            return Collections.emptyList();
        }

        String normSubject = subject != null ? subject.trim() : "";
        List<SimilarCardMatch> matches = new ArrayList<>();

        for (MistakeCard cand : existing) {
            if (cand == null || cand.isArchived) continue;
            if (cand.questionMd == null || cand.questionMd.trim().isEmpty()) continue;
            if (!normSubject.isEmpty() && !cand.subject.isEmpty()
                    && !normSubject.equalsIgnoreCase(cand.subject.trim())) {
                continue;
            }

            Set<String> candTokens = extractTokens(cand.questionMd);
            double sim = jaccardSimilarity(queryTokens, candTokens);
            if (sim >= threshold) {
                matches.add(new SimilarCardMatch(cand, sim));
            }
        }

        matches.sort((a, b) -> Double.compare(b.similarity, a.similarity));
        if (matches.size() > topK) {
            return new ArrayList<>(matches.subList(0, topK));
        }
        return matches;
    }

    // ---- Internal helpers ----

    private static int adjacencyPenalty(MistakeCard a, MistakeCard b) {
        int penalty = 0;
        if (sharesAnyTag(a.knowledgeTags, b.knowledgeTags)) {
            penalty += 2;
        }
        if (!a.questionType.isEmpty() && a.questionType.equalsIgnoreCase(b.questionType)) {
            penalty += 1;
        }
        return penalty;
    }

    private static boolean sharesAnyTag(List<String> tagsA, List<String> tagsB) {
        if (tagsA == null || tagsB == null || tagsA.isEmpty() || tagsB.isEmpty()) {
            return false;
        }
        for (String ta : tagsA) {
            for (String tb : tagsB) {
                if (ta.equalsIgnoreCase(tb)) return true;
            }
        }
        return false;
    }

    static Set<String> extractTokens(String raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptySet();
        // Strip common LaTeX control words (\frac, \sqrt, \left, etc.) and markdown symbols
        String cleaned = raw
                .replaceAll("\\\\[a-zA-Z]+", " ")
                .replaceAll("[$^*_~`#>{}\\[\\]()\\\\|]", " ")
                .toLowerCase(Locale.US);

        Set<String> tokens = new HashSet<>();
        StringBuilder latinBuf = new StringBuilder();
        StringBuilder cjkBuf = new StringBuilder();

        for (int i = 0; i < cleaned.length(); i++) {
            char ch = cleaned.charAt(i);
            if (isCjk(ch)) {
                flushLatin(latinBuf, tokens);
                cjkBuf.append(ch);
            } else if (Character.isLetterOrDigit(ch)) {
                flushCjk(cjkBuf, tokens);
                latinBuf.append(ch);
            } else {
                flushLatin(latinBuf, tokens);
                flushCjk(cjkBuf, tokens);
            }
        }
        flushLatin(latinBuf, tokens);
        flushCjk(cjkBuf, tokens);

        return tokens;
    }

    private static void flushLatin(StringBuilder buf, Set<String> tokens) {
        if (buf.length() == 0) return;
        String word = buf.toString();
        tokens.add(word);
        buf.setLength(0);
    }

    private static void flushCjk(StringBuilder buf, Set<String> tokens) {
        int len = buf.length();
        if (len == 0) return;
        if (len == 1) {
            tokens.add(buf.toString());
        } else {
            for (int i = 0; i < len - 1; i++) {
                tokens.add(buf.substring(i, i + 2));
            }
        }
        buf.setLength(0);
    }

    private static boolean isCjk(char ch) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(ch);
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS;
    }

    static double jaccardSimilarity(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) return 0.0;
        Set<String> smaller = a.size() <= b.size() ? a : b;
        Set<String> larger = a.size() <= b.size() ? b : a;
        int intersection = 0;
        for (String token : smaller) {
            if (larger.contains(token)) intersection++;
        }
        int union = a.size() + b.size() - intersection;
        return union == 0 ? 0.0 : (double) intersection / union;
    }
}
