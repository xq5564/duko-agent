package com.duko.app.phone;

import android.app.KeyguardManager;
import android.content.Context;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * 统一手机操控安全闸门（SafetyGate）：
 * 1. 硬性禁区：锁屏、密码框、支付确认关键词 -> 强制拦截并触发 handoff 交还人工
 * 2. 分应用规则：金融/支付类 App 默认 Hands Off（禁止接管）；通讯类 App 默认每步确认
 */
public final class SafetyGate {
    public enum Decision {
        ALLOW,
        REQUIRE_CONFIRM,
        BLOCK_HANDOFF
    }

    public static final class CheckResult {
        public final Decision decision;
        public final String reason;

        public CheckResult(Decision decision, String reason) {
            this.decision = decision;
            this.reason = reason;
        }
    }

    // 金融与支付类 App：默认硬性禁止接管（Hands Off）
    private static final Set<String> HANDS_OFF_PACKAGES = new HashSet<>(Arrays.asList(
        "com.eg.android.AlipayGphone",       // 支付宝
        "com.unionpay",                      // 云闪付
        "com.icbc",                          // 工商银行
        "com.chinamworld.main",              // 建设银行
        "com.android.bankabc",               // 农业银行
        "com.chinamworld.bocmbci",           // 中国银行
        "com.bankcomm.Bankcomm",             // 交通银行
        "cmb.pb",                            // 招商银行
        "com.pingan.paces.ccms",             // 平安口袋银行
        "com.spdbccc.app",                   // 浦发
        "com.ecitic.bank.mobile"             // 中信银行
    ));

    // 通讯与社交类 App：默认写操作每步确认（Every Step）
    private static final Set<String> CONFIRM_PACKAGES = new HashSet<>(Arrays.asList(
        "com.tencent.mm",                    // 微信
        "com.tencent.mobileqq",              // QQ
        "com.android.mms",                   // 短信
        "com.google.android.apps.messaging", // Google 信息
        "com.alibaba.android.rimet",         // 钉钉
        "com.ss.android.lark",               // 飞书
        "com.tencent.wework"                 // 企业微信
    ));

    private static final String[] PAYMENT_KEYWORDS = {
        "确认支付", "立即支付", "立即付款", "确认付款", "输入支付密码",
        "免密支付", "指纹支付", "刷脸支付", "确认转账", "立即转账", "付款码"
    };

    public static CheckResult evaluate(Context ctx, String currentPackage, UiTreeCapture.UiSnapshot snapshot,
                                       String action, String targetText) {
        // 1. 锁屏状态检查
        try {
            KeyguardManager km = (KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE);
            if (km != null && km.isKeyguardLocked()) {
                return new CheckResult(Decision.BLOCK_HANDOFF, "当前处于锁屏状态，请先由您手动解锁屏幕后再继续。");
            }
        } catch (Exception ignored) {}

        String pkg = currentPackage != null ? currentPackage : "";
        // 2. 金融类 App 硬性禁止接管
        if (HANDS_OFF_PACKAGES.contains(pkg) || pkg.contains(".bank") || pkg.contains("wallet")) {
            return new CheckResult(Decision.BLOCK_HANDOFF, "安全护栏已拦截：当前为金融/支付类应用（" + pkg + "），默认禁止自动操控，请您亲自操作。");
        }

        // 3. 密码框 / 支付确认关键词硬性拦截
        if (snapshot != null && snapshot.hasPasswordField && ("type".equals(action) || "tap".equals(action))) {
            return new CheckResult(Decision.BLOCK_HANDOFF, "安全护栏已拦截：检测到密码输入框，请您手动输入密码后继续。");
        }
        String checkTxt = (targetText != null ? targetText : "") + " " + (snapshot != null ? snapshot.formattedTree : "");
        if ("tap".equals(action) || "tap_xy".equals(action)) {
            for (String kw : PAYMENT_KEYWORDS) {
                if (targetText != null && targetText.contains(kw)) {
                    return new CheckResult(Decision.BLOCK_HANDOFF, "安全护栏已拦截：检测到高风险支付/转账动作「" + kw + "」，已交还人工确认。");
                }
            }
            if (checkTxt.contains("输入支付密码") || checkTxt.contains("确认支付")) {
                return new CheckResult(Decision.BLOCK_HANDOFF, "安全护栏已拦截：当前页面为支付确认页，已交还人工处理。");
            }
        }

        // 4. 通讯类 App 写操作需人工审批确认
        if (CONFIRM_PACKAGES.contains(pkg) && ("tap".equals(action) || "tap_xy".equals(action) || "type".equals(action))) {
            return new CheckResult(Decision.REQUIRE_CONFIRM, "通讯类应用写操作需确认：" + action + (targetText != null && !targetText.isEmpty() ? ("「" + targetText + "」") : ""));
        }

        return new CheckResult(Decision.ALLOW, "");
    }
}
