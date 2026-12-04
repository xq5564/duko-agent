package com.duko.app.phone;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import com.duko.app.PrivacyMasker;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 屏幕 UI 节点树抓取与裁剪（UiTreeCapture）：
 * - 严格过滤屏幕外不可见节点，并裁剪 bounds 到屏幕可视范围内，避免横滑 Banner 占满配额或中心点越界
 * - 对可点击/可编辑父容器自动聚合非交互子节点文本，消除「无文字容器 + 不可点文字」拆裂
 * - 记录 viewId + text + bounds 供点击前实时重定位与 Set-of-Mark 视觉标注
 */
public final class UiTreeCapture {
    private static final int MAX_NODES = 160;
    private static final int MAX_DEPTH = 30;

    public static final class NodeEntry {
        public final int id;
        public final String className;
        public final String viewId;
        public final String text;
        public final String desc;
        public final Rect bounds;
        public final boolean clickable;
        public final boolean editable;
        public final boolean scrollable;
        public final boolean password;

        public NodeEntry(int id, String className, String viewId, String text, String desc, Rect bounds,
                         boolean clickable, boolean editable, boolean scrollable, boolean password) {
            this.id = id;
            this.className = className;
            this.viewId = viewId;
            this.text = text;
            this.desc = desc;
            this.bounds = bounds;
            this.clickable = clickable;
            this.editable = editable;
            this.scrollable = scrollable;
            this.password = password;
        }

        public String label() {
            if (!text.isEmpty()) return text;
            if (!desc.isEmpty()) return desc;
            return "";
        }
    }

    public static final class UiSnapshot {
        public final String packageName;
        public final int screenWidth;
        public final int screenHeight;
        public final Map<Integer, NodeEntry> nodes = new LinkedHashMap<>();
        public final String formattedTree;
        public final boolean hasPasswordField;

        public UiSnapshot(String packageName, int screenWidth, int screenHeight,
                          Map<Integer, NodeEntry> nodes, String formattedTree, boolean hasPasswordField) {
            this.packageName = packageName;
            this.screenWidth = screenWidth;
            this.screenHeight = screenHeight;
            this.nodes.putAll(nodes);
            this.formattedTree = formattedTree;
            this.hasPasswordField = hasPasswordField;
        }
    }

    public static UiSnapshot capture(AccessibilityNodeInfo root, String fallbackPackage,
                                     int screenW, int screenH, float density, int densityDpi) {
        Map<Integer, NodeEntry> map = new LinkedHashMap<>();
        StringBuilder sb = new StringBuilder();
        String pkg = fallbackPackage != null ? fallbackPackage : "";
        boolean[] hasPwd = {false};
        if (root != null && root.getPackageName() != null) {
            pkg = root.getPackageName().toString();
        }
        sb.append("[当前应用] ").append(pkg).append("\n");
        if (screenW > 0 && screenH > 0) {
            sb.append("[屏幕分辨率] ").append(screenW).append("x").append(screenH)
              .append(" (density=").append(density).append(", ").append(densityDpi).append("dpi)\n");
        }
        if (root != null) {
            int[] nextId = {1};
            traverse(root, map, sb, nextId, hasPwd, 0, screenW, screenH, false);
        } else {
            sb.append("(暂未获取到当前窗口控件树)");
        }
        return new UiSnapshot(pkg, screenW, screenH, map, sb.toString().trim(), hasPwd[0]);
    }

    private static void traverse(AccessibilityNodeInfo node, Map<Integer, NodeEntry> map,
                                 StringBuilder sb, int[] nextId, boolean[] hasPwd,
                                 int depth, int screenW, int screenH, boolean absorbedByClickableParent) {
        if (node == null || depth > MAX_DEPTH || nextId[0] > MAX_NODES) return;
        if (!node.isVisibleToUser()) return;

        Rect r = new Rect();
        node.getBoundsInScreen(r);

        // 裁剪到屏幕可视区域，直接跳过完全在屏幕外的元素（如横滑 Banner 不可见卡片）
        if (screenW > 0 && screenH > 0) {
            if (r.right <= 0 || r.left >= screenW || r.bottom <= 0 || r.top >= screenH) {
                return;
            }
            r.left = Math.max(0, r.left);
            r.top = Math.max(0, r.top);
            r.right = Math.min(screenW, r.right);
            r.bottom = Math.min(screenH, r.bottom);
        }
        if (r.width() < 6 || r.height() < 6) return;

        boolean pwd = node.isPassword();
        if (pwd) hasPwd[0] = true;

        String text = cleanText(node.getText());
        String desc = cleanText(node.getContentDescription());
        if (pwd) text = "******";

        String rawId = node.getViewIdResourceName() != null ? node.getViewIdResourceName() : "";
        String shortId = "";
        if (!rawId.isEmpty()) {
            int slash = rawId.lastIndexOf('/');
            shortId = (slash >= 0 && slash + 1 < rawId.length()) ? rawId.substring(slash + 1) : rawId;
        }

        boolean clickable = node.isClickable();
        boolean editable = node.isEditable();
        boolean scrollable = node.isScrollable();
        boolean interactive = clickable || editable;

        // 若当前节点是可点击/可编辑容器且自身无文字，向上聚合非交互子节点的文本，让按钮语义一步到位
        boolean mergedChildrenText = false;
        if (interactive && text.isEmpty() && desc.isEmpty() && !pwd) {
            String aggregated = collectNonInteractiveDescendantText(node, 0);
            if (!aggregated.isEmpty()) {
                text = aggregated;
                mergedChildrenText = true;
            }
        }

        // 跳过超大无文字纯布局背景容器（如占满整屏的 clickable FrameLayout）
        boolean isGiantBlankContainer = screenW > 0 && screenH > 0
            && r.width() > screenW * 0.92f && r.height() > screenH * 0.78f
            && text.isEmpty() && desc.isEmpty() && !editable;

        boolean shouldEmit = false;
        if (!isGiantBlankContainer) {
            if (interactive) {
                shouldEmit = true;
            } else if (!absorbedByClickableParent && (!text.isEmpty() || !desc.isEmpty())) {
                shouldEmit = true;
            }
        }

        if (shouldEmit) {
            String cls = node.getClassName() != null ? node.getClassName().toString() : "View";
            int dot = cls.lastIndexOf('.');
            if (dot >= 0 && dot + 1 < cls.length()) cls = cls.substring(dot + 1);

            String display = !text.isEmpty() ? text : desc;
            if (!pwd && !display.isEmpty()) {
                display = PrivacyMasker.maskScreenIfReady(display);
            }
            if (display.length() > 56) display = display.substring(0, 56) + "…";

            int id = nextId[0]++;
            map.put(id, new NodeEntry(id, cls, shortId, text, desc, new Rect(r), clickable, editable, scrollable, pwd));

            sb.append("[#").append(id).append("] ").append(cls);
            if (!display.isEmpty()) sb.append(" \"").append(display).append("\"");
            StringBuilder flags = new StringBuilder();
            if (clickable) flags.append("clickable,");
            if (editable) flags.append("editable,");
            if (scrollable) flags.append("scrollable,");
            if (pwd) flags.append("password,");
            if (flags.length() > 0) {
                flags.setLength(flags.length() - 1);
                sb.append(" (").append(flags).append(")");
            }
            if (!shortId.isEmpty()) sb.append(" id=").append(shortId);
            sb.append(" bounds=[").append(r.left).append(",").append(r.top).append(",")
              .append(r.right).append(",").append(r.bottom).append("]")
              .append(" center=(").append(r.centerX()).append(",").append(r.centerY()).append(")\n");
        }

        boolean nextAbsorbed = absorbedByClickableParent || mergedChildrenText;
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount && nextId[0] <= MAX_NODES; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                traverse(child, map, sb, nextId, hasPwd, depth + 1, screenW, screenH, nextAbsorbed);
                try { child.recycle(); } catch (Exception ignored) {}
            }
        }
    }

    private static String collectNonInteractiveDescendantText(AccessibilityNodeInfo parent, int depth) {
        if (parent == null || depth > 5) return "";
        Set<String> parts = new LinkedHashSet<>();
        collectTextHelper(parent, parts, 0);
        if (parts.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        for (String p : parts) {
            if (out.length() > 0) out.append(" ");
            out.append(p);
            if (out.length() >= 60) break;
        }
        return out.toString().trim();
    }

    private static void collectTextHelper(AccessibilityNodeInfo node, Set<String> parts, int depth) {
        if (node == null || depth > 5 || parts.size() >= 6) return;
        int count = node.getChildCount();
        for (int i = 0; i < count && parts.size() < 6; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try {
                if (!child.isVisibleToUser()) continue;
                // 遇到嵌套可点击/可编辑子控件则停止向其内部聚合，保留该子控件独立输出
                if (child.isClickable() || child.isEditable()) continue;
                String t = cleanText(child.getText());
                String d = cleanText(child.getContentDescription());
                if (!t.isEmpty()) parts.add(t);
                else if (!d.isEmpty()) parts.add(d);
                collectTextHelper(child, parts, depth + 1);
            } finally {
                try { child.recycle(); } catch (Exception ignored) {}
            }
        }
    }

    private static String cleanText(CharSequence cs) {
        if (cs == null) return "";
        return cs.toString().replaceAll("\\s+", " ").trim();
    }
}
