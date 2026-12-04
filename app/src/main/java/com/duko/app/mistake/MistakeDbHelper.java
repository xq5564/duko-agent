package com.duko.app.mistake;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import com.duko.app.mistake.MistakeModels.Confidence;
import com.duko.app.mistake.MistakeModels.ErrorReason;
import com.duko.app.mistake.MistakeModels.ExamGoal;
import com.duko.app.mistake.MistakeModels.FsrsState;
import com.duko.app.mistake.MistakeModels.MistakeCard;
import com.duko.app.mistake.MistakeModels.MistakeReviewLog;
import com.duko.app.mistake.MistakeModels.MistakeStats;
import com.duko.app.mistake.MistakeModels.MistakeVariant;
import com.duko.app.mistake.MistakeModels.ParseStatus;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Local-first SQLite persistence layer for the Duko Android Mistake Book.
 * Database: duko_mistakes.db
 */
public final class MistakeDbHelper extends SQLiteOpenHelper {

    private static final String DB_NAME = "duko_mistakes.db";
    private static final int DB_VERSION = 2;

    private static final String TABLE_EXAM_GOALS = "exam_goals";
    private static final String TABLE_CARDS = "mistake_cards";
    private static final String TABLE_VARIANTS = "mistake_variants";
    private static final String TABLE_REVIEW_LOGS = "mistake_review_logs";

    private static volatile MistakeDbHelper instance;

    private MistakeDbHelper(Context context) {
        super(context.getApplicationContext(), DB_NAME, null, DB_VERSION);
    }

    public static MistakeDbHelper getInstance(Context context) {
        if (instance == null) {
            synchronized (MistakeDbHelper.class) {
                if (instance == null) {
                    instance = new MistakeDbHelper(context);
                }
            }
        }
        return instance;
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + TABLE_EXAM_GOALS + " ("
                + "id TEXT PRIMARY KEY, "
                + "subject TEXT NOT NULL DEFAULT '', "
                + "exam_name TEXT NOT NULL DEFAULT '', "
                + "exam_date_millis INTEGER NOT NULL, "
                + "target_retention REAL NOT NULL DEFAULT 0.85, "
                + "created_at INTEGER NOT NULL"
                + ")");

        db.execSQL("CREATE TABLE " + TABLE_CARDS + " ("
                + "id TEXT PRIMARY KEY, "
                + "exam_goal_id TEXT, "
                + "subject TEXT NOT NULL DEFAULT '', "
                + "knowledge_tags TEXT NOT NULL DEFAULT '[]', "
                + "question_type TEXT NOT NULL DEFAULT '', "
                + "question_md TEXT NOT NULL DEFAULT '', "
                + "answer_md TEXT NOT NULL DEFAULT '', "
                + "analysis_md TEXT NOT NULL DEFAULT '', "
                + "question_image_path TEXT, "
                + "source_image_path TEXT, "
                + "parse_status TEXT NOT NULL DEFAULT 'PENDING', "
                + "parse_error TEXT, "
                + "error_reason TEXT NOT NULL DEFAULT 'CONCEPT_GAP', "
                + "initial_confidence TEXT NOT NULL DEFAULT 'MEDIUM', "
                + "hypercorrection_flag INTEGER NOT NULL DEFAULT 0, "
                + "fsrs_state INTEGER NOT NULL DEFAULT 0, "
                + "stability REAL NOT NULL DEFAULT 0.0, "
                + "difficulty REAL NOT NULL DEFAULT 0.0, "
                + "elapsed_days REAL NOT NULL DEFAULT 0.0, "
                + "scheduled_days REAL NOT NULL DEFAULT 0.0, "
                + "reps INTEGER NOT NULL DEFAULT 0, "
                + "lapses INTEGER NOT NULL DEFAULT 0, "
                + "due_at INTEGER NOT NULL DEFAULT 0, "
                + "last_review_at INTEGER NOT NULL DEFAULT 0, "
                + "is_archived INTEGER NOT NULL DEFAULT 0, "
                + "duplicate_of_id TEXT, "
                + "created_at INTEGER NOT NULL, "
                + "my_thought TEXT NOT NULL DEFAULT ''"
                + ")");

        db.execSQL("CREATE INDEX idx_cards_active_due ON " + TABLE_CARDS + " (is_archived, due_at)");
        db.execSQL("CREATE INDEX idx_cards_subject_active ON " + TABLE_CARDS + " (subject, is_archived)");
        db.execSQL("CREATE INDEX idx_cards_parse_status ON " + TABLE_CARDS + " (parse_status)");
        db.execSQL("CREATE INDEX idx_cards_exam_goal ON " + TABLE_CARDS + " (exam_goal_id)");

        db.execSQL("CREATE TABLE " + TABLE_VARIANTS + " ("
                + "id TEXT PRIMARY KEY, "
                + "card_id TEXT NOT NULL, "
                + "variant_question_md TEXT NOT NULL DEFAULT '', "
                + "variant_answer_md TEXT NOT NULL DEFAULT '', "
                + "variant_analysis_md TEXT NOT NULL DEFAULT '', "
                + "verified_by_sandbox INTEGER NOT NULL DEFAULT 0, "
                + "is_reported INTEGER NOT NULL DEFAULT 0, "
                + "is_used INTEGER NOT NULL DEFAULT 0, "
                + "created_at INTEGER NOT NULL, "
                + "FOREIGN KEY(card_id) REFERENCES " + TABLE_CARDS + "(id) ON DELETE CASCADE"
                + ")");
        db.execSQL("CREATE INDEX idx_variants_card ON " + TABLE_VARIANTS + " (card_id, is_reported)");

        db.execSQL("CREATE TABLE " + TABLE_REVIEW_LOGS + " ("
                + "id TEXT PRIMARY KEY, "
                + "card_id TEXT NOT NULL, "
                + "rating INTEGER NOT NULL, "
                + "is_variant_practice INTEGER NOT NULL DEFAULT 0, "
                + "used_variant_id TEXT, "
                + "retrievability_at_review REAL NOT NULL DEFAULT 0.0, "
                + "stability_before REAL NOT NULL DEFAULT 0.0, "
                + "stability_after REAL NOT NULL DEFAULT 0.0, "
                + "difficulty_after REAL NOT NULL DEFAULT 0.0, "
                + "scheduled_days REAL NOT NULL DEFAULT 0.0, "
                + "review_duration_ms INTEGER NOT NULL DEFAULT 0, "
                + "reviewed_at INTEGER NOT NULL, "
                + "FOREIGN KEY(card_id) REFERENCES " + TABLE_CARDS + "(id) ON DELETE CASCADE"
                + ")");
        db.execSQL("CREATE INDEX idx_logs_card ON " + TABLE_REVIEW_LOGS + " (card_id, reviewed_at)");
        db.execSQL("CREATE INDEX idx_logs_reviewed_at ON " + TABLE_REVIEW_LOGS + " (reviewed_at)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            try {
                db.execSQL("ALTER TABLE " + TABLE_CARDS + " ADD COLUMN my_thought TEXT NOT NULL DEFAULT ''");
            } catch (Exception ignored) {}
        }
    }

    // ---- Card CRUD & Queries ----

    public synchronized void insertCard(MistakeCard card) {
        SQLiteDatabase db = getWritableDatabase();
        db.insertWithOnConflict(TABLE_CARDS, null, toCardValues(card), SQLiteDatabase.CONFLICT_REPLACE);
    }

    public synchronized MistakeCard getCardById(String cardId) {
        if (cardId == null || cardId.isEmpty()) return null;
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.query(TABLE_CARDS, null, "id = ?", new String[]{cardId}, null, null, null)) {
            if (c.moveToFirst()) {
                return fromCardCursor(c);
            }
        }
        return null;
    }

    public synchronized List<MistakeCard> getDueCards(long nowMillis) {
        SQLiteDatabase db = getReadableDatabase();
        List<MistakeCard> list = new ArrayList<>();
        try (Cursor c = db.query(
                TABLE_CARDS,
                null,
                "is_archived = 0 AND due_at <= ?",
                new String[]{String.valueOf(nowMillis)},
                null,
                null,
                "due_at ASC, created_at ASC"
        )) {
            while (c.moveToNext()) {
                list.add(fromCardCursor(c));
            }
        }
        return list;
    }

    public synchronized List<MistakeCard> getActiveCardsBySubject(String subject) {
        if (subject == null || subject.trim().isEmpty()) {
            return getAllActiveCards();
        }
        SQLiteDatabase db = getReadableDatabase();
        List<MistakeCard> list = new ArrayList<>();
        try (Cursor c = db.query(
                TABLE_CARDS,
                null,
                "is_archived = 0 AND subject = ?",
                new String[]{subject.trim()},
                null,
                null,
                "due_at ASC, created_at DESC"
        )) {
            while (c.moveToNext()) {
                list.add(fromCardCursor(c));
            }
        }
        return list;
    }

    public synchronized List<MistakeCard> getAllActiveCards() {
        return getAllCards(false);
    }

    public synchronized List<MistakeCard> getAllCards(boolean includeArchived) {
        SQLiteDatabase db = getReadableDatabase();
        List<MistakeCard> list = new ArrayList<>();
        String selection = includeArchived ? null : "is_archived = 0";
        try (Cursor c = db.query(
                TABLE_CARDS,
                null,
                selection,
                null,
                null,
                null,
                "created_at DESC"
        )) {
            while (c.moveToNext()) {
                list.add(fromCardCursor(c));
            }
        }
        return list;
    }

    public synchronized void updateParseStatus(String cardId, ParseStatus status, String parseError) {
        if (cardId == null || cardId.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("parse_status", (status != null ? status : ParseStatus.PENDING).name());
        if (parseError != null && !parseError.trim().isEmpty()) {
            cv.put("parse_error", parseError);
        } else {
            cv.putNull("parse_error");
        }
        db.update(TABLE_CARDS, cv, "id = ?", new String[]{cardId});
    }

    public synchronized void updateParseResult(
            String cardId,
            String subject,
            List<String> knowledgeTags,
            String questionType,
            String questionMd,
            String answerMd,
            String analysisMd,
            ParseStatus status,
            String parseError
    ) {
        if (cardId == null || cardId.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        if (subject != null && !subject.trim().isEmpty()) {
            cv.put("subject", subject.trim());
        }
        if (knowledgeTags != null) {
            cv.put("knowledge_tags", serializeTags(knowledgeTags));
        }
        if (questionType != null) {
            cv.put("question_type", questionType.trim());
        }
        if (questionMd != null && !questionMd.trim().isEmpty()) {
            cv.put("question_md", questionMd);
        }
        if (answerMd != null) {
            cv.put("answer_md", answerMd);
        }
        if (analysisMd != null) {
            cv.put("analysis_md", analysisMd);
        }
        cv.put("parse_status", (status != null ? status : ParseStatus.READY).name());
        if (parseError != null && !parseError.trim().isEmpty()) {
            cv.put("parse_error", parseError);
        } else {
            cv.putNull("parse_error");
        }
        db.update(TABLE_CARDS, cv, "id = ?", new String[]{cardId});
    }

    public synchronized void setCardArchived(String cardId, boolean archived) {
        if (cardId == null || cardId.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("is_archived", archived ? 1 : 0);
        db.update(TABLE_CARDS, cv, "id = ?", new String[]{cardId});
    }

    public synchronized void deleteCard(String cardId) {
        if (cardId == null || cardId.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        db.delete(TABLE_CARDS, "id = ?", new String[]{cardId});
    }

    public synchronized void updateCardFsrsAndInsertLog(MistakeCard updatedCard, MistakeReviewLog log) {
        if (updatedCard == null || log == null) return;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            ContentValues cardCv = new ContentValues();
            cardCv.put("fsrs_state", updatedCard.fsrsState.getValue());
            cardCv.put("stability", updatedCard.stability);
            cardCv.put("difficulty", updatedCard.difficulty);
            cardCv.put("elapsed_days", updatedCard.elapsedDays);
            cardCv.put("scheduled_days", updatedCard.scheduledDays);
            cardCv.put("reps", updatedCard.reps);
            cardCv.put("lapses", updatedCard.lapses);
            cardCv.put("due_at", updatedCard.dueAt);
            cardCv.put("last_review_at", updatedCard.lastReviewAt);
            db.update(TABLE_CARDS, cardCv, "id = ?", new String[]{updatedCard.id});

            ContentValues logCv = new ContentValues();
            logCv.put("id", log.id);
            logCv.put("card_id", log.cardId);
            logCv.put("rating", log.rating.getValue());
            logCv.put("is_variant_practice", log.isVariantPractice ? 1 : 0);
            if (log.usedVariantId != null) {
                logCv.put("used_variant_id", log.usedVariantId);
            } else {
                logCv.putNull("used_variant_id");
            }
            logCv.put("retrievability_at_review", log.retrievabilityAtReview);
            logCv.put("stability_before", log.stabilityBefore);
            logCv.put("stability_after", log.stabilityAfter);
            logCv.put("difficulty_after", log.difficultyAfter);
            logCv.put("scheduled_days", log.scheduledDays);
            logCv.put("review_duration_ms", log.reviewDurationMs);
            logCv.put("reviewed_at", log.reviewedAt);
            db.insertWithOnConflict(TABLE_REVIEW_LOGS, null, logCv, SQLiteDatabase.CONFLICT_REPLACE);

            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    // ---- Variants ----

    public synchronized void insertVariant(MistakeVariant variant) {
        if (variant == null) return;
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("id", variant.id);
        cv.put("card_id", variant.cardId);
        cv.put("variant_question_md", variant.variantQuestionMd);
        cv.put("variant_answer_md", variant.variantAnswerMd);
        cv.put("variant_analysis_md", variant.variantAnalysisMd);
        cv.put("verified_by_sandbox", variant.verifiedBySandbox ? 1 : 0);
        cv.put("is_reported", variant.isReported ? 1 : 0);
        cv.put("is_used", variant.isUsed ? 1 : 0);
        cv.put("created_at", variant.createdAt);
        db.insertWithOnConflict(TABLE_VARIANTS, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public synchronized void markVariantReported(String variantId) {
        if (variantId == null || variantId.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("is_reported", 1);
        db.update(TABLE_VARIANTS, cv, "id = ?", new String[]{variantId});
    }

    public synchronized void markVariantUsed(String variantId) {
        if (variantId == null || variantId.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("is_used", 1);
        db.update(TABLE_VARIANTS, cv, "id = ?", new String[]{variantId});
    }

    public synchronized List<MistakeVariant> listVariantsForCard(String cardId) {
        return listVariantsForCard(cardId, false);
    }

    public synchronized List<MistakeVariant> listVariantsForCard(String cardId, boolean includeReported) {
        if (cardId == null || cardId.isEmpty()) return Collections.emptyList();
        SQLiteDatabase db = getReadableDatabase();
        List<MistakeVariant> list = new ArrayList<>();
        String selection = includeReported ? "card_id = ?" : "card_id = ? AND is_reported = 0";
        try (Cursor c = db.query(
                TABLE_VARIANTS,
                null,
                selection,
                new String[]{cardId},
                null,
                null,
                "is_used ASC, created_at DESC"
        )) {
            while (c.moveToNext()) {
                list.add(new MistakeVariant(
                        c.getString(c.getColumnIndexOrThrow("id")),
                        c.getString(c.getColumnIndexOrThrow("card_id")),
                        c.getString(c.getColumnIndexOrThrow("variant_question_md")),
                        c.getString(c.getColumnIndexOrThrow("variant_answer_md")),
                        c.getString(c.getColumnIndexOrThrow("variant_analysis_md")),
                        c.getInt(c.getColumnIndexOrThrow("verified_by_sandbox")) != 0,
                        c.getInt(c.getColumnIndexOrThrow("is_reported")) != 0,
                        c.getInt(c.getColumnIndexOrThrow("is_used")) != 0,
                        c.getLong(c.getColumnIndexOrThrow("created_at"))
                ));
            }
        }
        return list;
    }

    // ---- Exam Goals ----

    public synchronized void upsertExamGoal(ExamGoal goal) {
        if (goal == null) return;
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("id", goal.id);
        cv.put("subject", goal.subject);
        cv.put("exam_name", goal.examName);
        cv.put("exam_date_millis", goal.examDateMillis);
        cv.put("target_retention", goal.targetRetention);
        cv.put("created_at", goal.createdAt);
        db.insertWithOnConflict(TABLE_EXAM_GOALS, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public synchronized List<ExamGoal> listExamGoals() {
        SQLiteDatabase db = getReadableDatabase();
        List<ExamGoal> list = new ArrayList<>();
        try (Cursor c = db.query(
                TABLE_EXAM_GOALS,
                null,
                null,
                null,
                null,
                null,
                "exam_date_millis ASC"
        )) {
            while (c.moveToNext()) {
                list.add(new ExamGoal(
                        c.getString(c.getColumnIndexOrThrow("id")),
                        c.getString(c.getColumnIndexOrThrow("subject")),
                        c.getString(c.getColumnIndexOrThrow("exam_name")),
                        c.getLong(c.getColumnIndexOrThrow("exam_date_millis")),
                        c.getDouble(c.getColumnIndexOrThrow("target_retention")),
                        c.getLong(c.getColumnIndexOrThrow("created_at"))
                ));
            }
        }
        return list;
    }

    public synchronized void deleteExamGoal(String goalId) {
        if (goalId == null || goalId.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        db.delete(TABLE_EXAM_GOALS, "id = ?", new String[]{goalId});
    }

    // ---- Duplicate Merge ----

    public synchronized void mergeDuplicateCard(String duplicateCardId, String targetCardId) {
        if (duplicateCardId == null || targetCardId == null
                || duplicateCardId.isEmpty() || targetCardId.isEmpty()
                || duplicateCardId.equals(targetCardId)) {
            return;
        }
        MistakeCard dup = getCardById(duplicateCardId);
        MistakeCard target = getCardById(targetCardId);
        if (dup == null || target == null) return;

        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            // Archive duplicate and point to target
            ContentValues dupCv = new ContentValues();
            dupCv.put("is_archived", 1);
            dupCv.put("duplicate_of_id", targetCardId);
            db.update(TABLE_CARDS, dupCv, "id = ?", new String[]{duplicateCardId});

            // Merge any unique knowledge tags and elevate hypercorrectionFlag if duplicate had it
            List<String> mergedTags = new ArrayList<>(target.knowledgeTags);
            for (String tag : dup.knowledgeTags) {
                if (!mergedTags.contains(tag)) {
                    mergedTags.add(tag);
                }
            }
            ContentValues targetCv = new ContentValues();
            targetCv.put("knowledge_tags", serializeTags(mergedTags));
            if (dup.hypercorrectionFlag && !target.hypercorrectionFlag) {
                targetCv.put("hypercorrection_flag", 1);
            }
            // Pull target dueAt earlier if duplicate was caught freshly
            if (dup.dueAt > 0 && (target.dueAt <= 0 || dup.dueAt < target.dueAt)) {
                targetCv.put("due_at", dup.dueAt);
            }
            db.update(TABLE_CARDS, targetCv, "id = ?", new String[]{targetCardId});

            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    // ---- Stats ----

    public synchronized MistakeStats getStats(long nowMillis) {
        List<MistakeCard> active = getAllActiveCards();
        if (active.isEmpty()) {
            return new MistakeStats(0, 0, 0.0, Collections.emptyMap(), Collections.emptyList(), 0);
        }

        FsrsEngine fsrs = new FsrsEngine();
        int dueCount = 0;
        int hyperCount = 0;
        double totalR = 0.0;

        Map<String, double[]> subjectAcc = new LinkedHashMap<>(); // [sumR, count]
        Map<String, double[]> tagAcc = new HashMap<>();           // [sumR, count]

        for (MistakeCard card : active) {
            if (card.dueAt <= nowMillis) dueCount++;
            if (card.hypercorrectionFlag) hyperCount++;

            double r = fsrs.predictRetrievabilityAt(card, nowMillis);
            totalR += r;

            String subj = card.subject.isEmpty() ? "未分类" : card.subject;
            double[] sArr = subjectAcc.computeIfAbsent(subj, k -> new double[2]);
            sArr[0] += r;
            sArr[1] += 1.0;

            for (String tag : card.knowledgeTags) {
                double[] tArr = tagAcc.computeIfAbsent(tag, k -> new double[2]);
                tArr[0] += r;
                tArr[1] += 1.0;
            }
        }

        Map<String, Double> subjectMastery = new LinkedHashMap<>();
        for (Map.Entry<String, double[]> entry : subjectAcc.entrySet()) {
            double[] acc = entry.getValue();
            subjectMastery.put(entry.getKey(), acc[1] > 0 ? acc[0] / acc[1] : 0.0);
        }

        List<Map.Entry<String, double[]>> tagEntries = new ArrayList<>(tagAcc.entrySet());
        tagEntries.sort((a, b) -> {
            double avgA = a.getValue()[0] / Math.max(1.0, a.getValue()[1]);
            double avgB = b.getValue()[0] / Math.max(1.0, b.getValue()[1]);
            int cmp = Double.compare(avgA, avgB); // Lowest retrievability first
            if (cmp != 0) return cmp;
            return Double.compare(b.getValue()[1], a.getValue()[1]); // More occurrences first
        });

        List<String> weakTags = new ArrayList<>();
        for (int i = 0; i < Math.min(5, tagEntries.size()); i++) {
            weakTags.add(tagEntries.get(i).getKey());
        }

        return new MistakeStats(
                dueCount,
                active.size(),
                totalR / active.size(),
                subjectMastery,
                weakTags,
                hyperCount
        );
    }

    // ---- Serialization helpers ----

    private static ContentValues toCardValues(MistakeCard card) {
        ContentValues cv = new ContentValues();
        cv.put("id", card.id);
        if (card.examGoalId != null) cv.put("exam_goal_id", card.examGoalId);
        else cv.putNull("exam_goal_id");
        cv.put("subject", card.subject);
        cv.put("knowledge_tags", serializeTags(card.knowledgeTags));
        cv.put("question_type", card.questionType);
        cv.put("question_md", card.questionMd);
        cv.put("answer_md", card.answerMd);
        cv.put("analysis_md", card.analysisMd);
        if (card.questionImagePath != null) cv.put("question_image_path", card.questionImagePath);
        else cv.putNull("question_image_path");
        if (card.sourceImagePath != null) cv.put("source_image_path", card.sourceImagePath);
        else cv.putNull("source_image_path");
        cv.put("parse_status", card.parseStatus.name());
        if (card.parseError != null) cv.put("parse_error", card.parseError);
        else cv.putNull("parse_error");
        cv.put("error_reason", card.errorReason.name());
        cv.put("initial_confidence", card.initialConfidence.name());
        cv.put("hypercorrection_flag", card.hypercorrectionFlag ? 1 : 0);
        cv.put("fsrs_state", card.fsrsState.getValue());
        cv.put("stability", card.stability);
        cv.put("difficulty", card.difficulty);
        cv.put("elapsed_days", card.elapsedDays);
        cv.put("scheduled_days", card.scheduledDays);
        cv.put("reps", card.reps);
        cv.put("lapses", card.lapses);
        cv.put("due_at", card.dueAt);
        cv.put("last_review_at", card.lastReviewAt);
        cv.put("is_archived", card.isArchived ? 1 : 0);
        if (card.duplicateOfId != null) cv.put("duplicate_of_id", card.duplicateOfId);
        else cv.putNull("duplicate_of_id");
        cv.put("created_at", card.createdAt);
        cv.put("my_thought", card.myThought != null ? card.myThought : "");
        return cv;
    }

    private static MistakeCard fromCardCursor(Cursor c) {
        int thoughtIdx = c.getColumnIndex("my_thought");
        String myThought = thoughtIdx >= 0 ? c.getString(thoughtIdx) : "";
        return new MistakeCard(
                c.getString(c.getColumnIndexOrThrow("id")),
                c.getString(c.getColumnIndexOrThrow("exam_goal_id")),
                c.getString(c.getColumnIndexOrThrow("subject")),
                deserializeTags(c.getString(c.getColumnIndexOrThrow("knowledge_tags"))),
                c.getString(c.getColumnIndexOrThrow("question_type")),
                c.getString(c.getColumnIndexOrThrow("question_md")),
                c.getString(c.getColumnIndexOrThrow("answer_md")),
                c.getString(c.getColumnIndexOrThrow("analysis_md")),
                c.getString(c.getColumnIndexOrThrow("question_image_path")),
                c.getString(c.getColumnIndexOrThrow("source_image_path")),
                ParseStatus.fromString(c.getString(c.getColumnIndexOrThrow("parse_status"))),
                c.getString(c.getColumnIndexOrThrow("parse_error")),
                ErrorReason.fromString(c.getString(c.getColumnIndexOrThrow("error_reason"))),
                Confidence.fromString(c.getString(c.getColumnIndexOrThrow("initial_confidence"))),
                c.getInt(c.getColumnIndexOrThrow("hypercorrection_flag")) != 0,
                FsrsState.fromValue(c.getInt(c.getColumnIndexOrThrow("fsrs_state"))),
                c.getDouble(c.getColumnIndexOrThrow("stability")),
                c.getDouble(c.getColumnIndexOrThrow("difficulty")),
                c.getDouble(c.getColumnIndexOrThrow("elapsed_days")),
                c.getDouble(c.getColumnIndexOrThrow("scheduled_days")),
                c.getInt(c.getColumnIndexOrThrow("reps")),
                c.getInt(c.getColumnIndexOrThrow("lapses")),
                c.getLong(c.getColumnIndexOrThrow("due_at")),
                c.getLong(c.getColumnIndexOrThrow("last_review_at")),
                c.getInt(c.getColumnIndexOrThrow("is_archived")) != 0,
                c.getString(c.getColumnIndexOrThrow("duplicate_of_id")),
                c.getLong(c.getColumnIndexOrThrow("created_at")),
                myThought
        );
    }

    private static String serializeTags(List<String> tags) {
        JSONArray arr = new JSONArray();
        if (tags != null) {
            for (String tag : tags) {
                if (tag != null && !tag.trim().isEmpty()) {
                    arr.put(tag.trim());
                }
            }
        }
        return arr.toString();
    }

    private static List<String> deserializeTags(String json) {
        if (json == null || json.trim().isEmpty()) return Collections.emptyList();
        List<String> tags = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                String val = arr.optString(i, "").trim();
                if (!val.isEmpty()) tags.add(val);
            }
        } catch (Exception ignored) {
            // Fallback comma split
            for (String part : json.split(",")) {
                String val = part.trim();
                if (!val.isEmpty()) tags.add(val);
            }
        }
        return tags;
    }
}
