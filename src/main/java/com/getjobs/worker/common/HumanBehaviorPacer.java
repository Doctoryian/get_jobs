package com.getjobs.worker.common;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 四平台共用「类人自然节律与浏览交互层」（v2.4.1）：
 * <p>
 * 严格遵循合规原则：仅通过降低节奏、模拟真实阅读/打字/休整节律来保护求职者个人账号，
 * 绝不绕过验证码、滑块或任何平台安全访问控制。
 * <ul>
 *   <li>长尾非均匀延时（正偏态分布，替代过于整齐的均匀随机）；</li>
 *   <li>卡片浏览阅读停顿 + JD 温和滚动（即使在抓岗预览或跳过岗位时也避免 0.1s 高速连切）；</li>
 *   <li>周期性工作-休整节律（每浏览 12–16 岗或每投递 5–7 岗自动休整，随时可被「停止」秒中断）；</li>
 *   <li>自然分段/逐字打招呼输入 + 发送前 1.5–3.4s 复核停顿；</li>
 *   <li>平滑滚动入视口（替代 instant 瞬跳）与关键词/平台顺序乱序工具。</li>
 * </ul>
 */
@Slf4j
public final class HumanBehaviorPacer {

    private static final long STOP_POLL_MS = 250L;

    private HumanBehaviorPacer() {}

    /**
     * 生成符合人类操作习惯的右偏态随机毫秒数（大多数落在中前段，偶尔出现自然长尾停顿），严格约束在 [minMs, maxMs]。
     */
    public static long sampleHumanDelayMillis(long minMs, long maxMs) {
        long lo = Math.max(0L, minMs);
        long hi = Math.max(lo, maxMs);
        if (lo == hi) return lo;
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        // 使用截断对数正态/右偏态映射：u 集中在 0.25~0.55，偶尔拖尾至 0.95+
        double g = rng.nextGaussian(); // mean 0, sd 1
        double skewed = Math.exp(g * 0.42 - 0.18); // median ~0.83, right-skewed
        double normalized = Math.max(0.0, Math.min(1.0, (skewed - 0.35) / 1.55));
        // 5% 概率出现稍长的走神/思考长尾
        if (rng.nextDouble() < 0.05) {
            normalized = 0.78 + rng.nextDouble() * 0.22;
        }
        return lo + Math.round((hi - lo) * normalized);
    }

    /** 可被停止信号实时打断（每 250ms 检查一次）的毫秒级等待。 */
    public static boolean interruptibleSleepMillis(long totalMs, BooleanSupplier shouldStop) {
        if (totalMs <= 0) return !(shouldStop != null && shouldStop.getAsBoolean());
        long deadline = System.currentTimeMillis() + totalMs;
        while (true) {
            if (shouldStop != null && shouldStop.getAsBoolean()) {
                return false;
            }
            long remain = deadline - System.currentTimeMillis();
            if (remain <= 0) {
                return true;
            }
            try {
                Thread.sleep(Math.min(STOP_POLL_MS, remain));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    /** 列表懒加载滚动间的自然停顿，避免每轮 10ms 极速触发大量翻页接口。 */
    public static void lazyLoadScrollPause(DeliverySafetyGuard.PacePreset preset, BooleanSupplier shouldStop) {
        DeliverySafetyGuard.PacePreset p = preset != null ? preset : DeliverySafetyGuard.PacePreset.BALANCED;
        long minMs = switch (p) {
            case RECOVERY -> 1300L;
            case CONSERVATIVE -> 850L;
            case FAST -> 420L;
            default -> 620L;
        };
        long maxMs = switch (p) {
            case RECOVERY -> 2800L;
            case CONSERVATIVE -> 1850L;
            case FAST -> 950L;
            default -> 1400L;
        };
        interruptibleSleepMillis(sampleHumanDelayMillis(minMs, maxMs), shouldStop);
    }

    /** 列表卡片预过滤跳过时的极短扫视停顿（不触发详情接口，保持视线移动自然）。 */
    public static void preFilterGlancePause(DeliverySafetyGuard.PacePreset preset, BooleanSupplier shouldStop) {
        DeliverySafetyGuard.PacePreset p = preset != null ? preset : DeliverySafetyGuard.PacePreset.BALANCED;
        long minMs = p == DeliverySafetyGuard.PacePreset.RECOVERY ? 350L : 180L;
        long maxMs = p == DeliverySafetyGuard.PacePreset.RECOVERY ? 850L : 520L;
        interruptibleSleepMillis(sampleHumanDelayMillis(minMs, maxMs), shouldStop);
    }

    /** 发送文本招呼语后、上传图片简历前的自然停顿（4.0–8.5s），避免文本与图片瞬时连发触发反垃圾评分。 */
    public static void preImageUploadPause(DeliverySafetyGuard.PacePreset preset, BooleanSupplier shouldStop) {
        DeliverySafetyGuard.PacePreset p = preset != null ? preset : DeliverySafetyGuard.PacePreset.BALANCED;
        long minMs = switch (p) {
            case RECOVERY -> 6000L;
            case CONSERVATIVE -> 4800L;
            case FAST -> 3200L;
            default -> 4000L;
        };
        long maxMs = switch (p) {
            case RECOVERY -> 10_500L;
            case CONSERVATIVE -> 8800L;
            case FAST -> 6000L;
            default -> 7800L;
        };
        interruptibleSleepMillis(sampleHumanDelayMillis(minMs, maxMs), shouldStop);
    }

    /** 平滑滚动目标元素到视口中部，替代机械的 instant 瞬间跳变（零 ElementHandle 泄漏，带 2.5s 超时保护）。 */
    public static void smoothScrollIntoView(Page page, Locator target, BooleanSupplier shouldStop) {
        if (page == null || target == null) return;
        try {
            target.evaluate(
                    "el => el.scrollIntoView({behavior: 'smooth', block: 'center'})",
                    null,
                    new Locator.EvaluateOptions().setTimeout(2500)
            );
            interruptibleSleepMillis(sampleHumanDelayMillis(320L, 760L), shouldStop);
        } catch (Exception ignored) {
            try {
                target.scrollIntoViewIfNeeded(new Locator.ScrollIntoViewIfNeededOptions().setTimeout(2500));
                interruptibleSleepMillis(sampleHumanDelayMillis(260L, 520L), shouldStop);
            } catch (Exception ignore2) {}
        }
    }

    /**
     * 浏览单张岗位卡片时的类人阅读停顿与温和 JD 滚动：
     * 无论抓岗预览、规则跳过还是准备投递，均保持自然阅读耗时，彻底杜绝 0.1 秒连切 20 个卡片。
     */
    public static void dwellOnJobCard(
            Page page,
            String jdScrollSelector,
            int jdCharLength,
            DeliverySafetyGuard.PacePreset preset,
            BooleanSupplier shouldStop
    ) {
        if (shouldStop != null && shouldStop.getAsBoolean()) return;
        DeliverySafetyGuard.PacePreset p = preset != null ? preset : DeliverySafetyGuard.PacePreset.BALANCED;
        long baseMin = switch (p) {
            case RECOVERY -> 3500L;
            case CONSERVATIVE -> 2100L;
            case FAST -> 950L;
            default -> 1500L;
        };
        long baseMax = switch (p) {
            case RECOVERY -> 7500L;
            case CONSERVATIVE -> 4800L;
            case FAST -> 2200L;
            default -> 3500L;
        };
        // JD 内容越长，额外增加 0 ~ 1.8s 自然阅读时间
        long lengthBonus = Math.min(1800L, Math.max(0L, jdCharLength) * 2L);
        long totalMs = sampleHumanDelayMillis(baseMin, baseMax) + sampleHumanDelayMillis(0L, lengthBonus);

        // 先停约 45% 阅读上半屏，再对 JD 区域温和滚动一次继续阅读
        long firstHalf = Math.round(totalMs * 0.45);
        if (!interruptibleSleepMillis(firstHalf, shouldStop)) return;

        if (page != null && jdScrollSelector != null && !jdScrollSelector.isBlank() && ThreadLocalRandom.current().nextDouble() < 0.72) {
            try {
                int deltaY = ThreadLocalRandom.current().nextInt(120, 320);
                page.evaluate(
                        "([sel, dy]) => { const el = document.querySelector(sel); if (el && el.scrollHeight > el.clientHeight) { el.scrollBy({top: dy, behavior: 'smooth'}); } }",
                        List.of(jdScrollSelector, deltaY)
                );
            } catch (Exception ignored) {}
        }
        interruptibleSleepMillis(totalMs - firstHalf, shouldStop);
    }

    /**
     * 模拟自然人工输入打招呼语，并在输入完毕后停顿 1.5–3.4 秒复核再发送（绝不 1ms 瞬填秒发）。
     */
    public static void typeGreetingNaturally(Page page, Locator input, String message, BooleanSupplier shouldStop) {
        if (input == null || message == null || message.isEmpty()) return;
        String text = message.trim();
        if (text.isEmpty()) return;

        input.click();
        if (!interruptibleSleepMillis(sampleHumanDelayMillis(280L, 650L), shouldStop)) return;

        boolean isTextareaOrInput = false;
        try {
            Object tagObj = input.evaluate("el => (el.tagName || '').toLowerCase()");
            if (tagObj instanceof String tag && ("textarea".equals(tag) || "input".equals(tag))) {
                isTextareaOrInput = true;
            }
        } catch (Exception ignored) {}

        // 将打招呼语拆成自然小片段（每段 2-5 字），兼顾真实击键节奏与中文字符零丢失
        List<String> chunks = splitIntoNaturalChunks(text);
        if (isTextareaOrInput) {
            for (String chunk : chunks) {
                if (shouldStop != null && shouldStop.getAsBoolean()) return;
                try {
                    long charDelay = sampleHumanDelayMillis(35L, 85L);
                    input.pressSequentially(chunk, new Locator.PressSequentiallyOptions().setDelay((double) charDelay));
                } catch (Exception ignored) {
                    break;
                }
                long pause = endsWithPunctuation(chunk)
                        ? sampleHumanDelayMillis(160L, 360L)
                        : sampleHumanDelayMillis(55L, 150L);
                if (!interruptibleSleepMillis(pause, shouldStop)) return;
            }
            // 最终以完整原文做一次幂等校准，防止部分中文输入法漏字，同时兼容严格契约校验
            if (shouldStop != null && shouldStop.getAsBoolean()) return;
            input.fill(text);
        } else {
            // contenteditable 节点分段追加并派发真实 input 事件
            StringBuilder acc = new StringBuilder();
            try {
                input.evaluate("el => { el.innerText = ''; el.dispatchEvent(new Event('input', {bubbles: true})); }");
            } catch (Exception ignored) {}
            for (String chunk : chunks) {
                if (shouldStop != null && shouldStop.getAsBoolean()) return;
                acc.append(chunk);
                String snapshot = acc.toString();
                try {
                    input.evaluate(
                            "(el, val) => { el.innerText = val; el.dispatchEvent(new Event('input', {bubbles: true})); }",
                            snapshot
                    );
                } catch (Exception e) {
                    try {
                        input.evaluate("(el, val) => { el.innerText = val; el.dispatchEvent(new Event('input', {bubbles: true})); }", text);
                    } catch (Exception ignore2) {}
                    break;
                }
                long pause = endsWithPunctuation(chunk)
                        ? sampleHumanDelayMillis(220L, 460L)
                        : sampleHumanDelayMillis(85L, 210L);
                if (!interruptibleSleepMillis(pause, shouldStop)) return;
            }
        }

        // 输入完成后模拟人眼快速复核文案再点发送（1.5–3.4s）
        interruptibleSleepMillis(sampleHumanDelayMillis(1500L, 3400L), shouldStop);
    }

    /** 勾选单条岗位复选框（如 51job）前的自然间隔停顿。 */
    public static void checkboxSelectPause(DeliverySafetyGuard.PacePreset preset, BooleanSupplier shouldStop) {
        DeliverySafetyGuard.PacePreset p = preset != null ? preset : DeliverySafetyGuard.PacePreset.BALANCED;
        long minMs = switch (p) {
            case RECOVERY -> 1600L;
            case CONSERVATIVE -> 1100L;
            case FAST -> 500L;
            default -> 800L;
        };
        long maxMs = switch (p) {
            case RECOVERY -> 3400L;
            case CONSERVATIVE -> 2600L;
            case FAST -> 1250L;
            default -> 2000L;
        };
        interruptibleSleepMillis(sampleHumanDelayMillis(minMs, maxMs), shouldStop);
    }

    /** 返回打乱后的新列表（不修改入参集合），避免每次巡航以固定机械顺序请求平台。 */
    public static <T> List<T> shuffledCopy(List<T> source) {
        if (source == null || source.size() <= 1) {
            return source == null ? List.of() : new ArrayList<>(source);
        }
        List<T> copy = new ArrayList<>(source);
        Collections.shuffle(copy, ThreadLocalRandom.current());
        return copy;
    }

    static List<String> splitIntoNaturalChunks(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        int len = text.length();
        int idx = 0;
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        while (idx < len) {
            int step = rng.nextInt(3, 7); // 3~6 字符为一组自然节奏片段
            int end = Math.min(len, idx + step);
            // 若紧邻中文/英文标点，顺带合入当前片段并在片段后停顿
            while (end < len && isPausePunctuation(text.charAt(end))) {
                end++;
            }
            out.add(text.substring(idx, end));
            idx = end;
        }
        return out;
    }

    private static boolean endsWithPunctuation(String s) {
        if (s == null || s.isEmpty()) return false;
        return isPausePunctuation(s.charAt(s.length() - 1));
    }

    private static boolean isPausePunctuation(char c) {
        return c == '，' || c == '。' || c == '！' || c == '？' || c == '；'
                || c == ',' || c == '.' || c == '!' || c == '?' || c == ';' || c == '\n';
    }

    /**
     * 单次任务会话内的「工作-休整」疲劳追踪器：
     * 每浏览 N 张岗位卡片（12–16 张随机）或每成功投递 M 个岗位（5–7 个随机），自动插入一次自然休整。
     */
    public static final class MicroBreakTracker {
        private final DeliverySafetyGuard.PacePreset preset;
        private int cardsSinceBreak = 0;
        private int deliveriesSinceBreak = 0;
        private int nextCardThreshold;
        private int nextDeliveryThreshold;

        public MicroBreakTracker(DeliverySafetyGuard.PacePreset preset) {
            this.preset = preset != null ? preset : DeliverySafetyGuard.PacePreset.BALANCED;
            this.nextCardThreshold = rollCardThreshold(this.preset);
            this.nextDeliveryThreshold = rollDeliveryThreshold(this.preset);
        }

        public synchronized boolean recordCardBrowsedAndMaybeBreak(BooleanSupplier shouldStop, Consumer<String> statusCb) {
            cardsSinceBreak++;
            if (cardsSinceBreak < nextCardThreshold) {
                return false;
            }
            cardsSinceBreak = 0;
            nextCardThreshold = rollCardThreshold(preset);
            long breakMs = sampleBreakMillis(preset, false);
            return executeBreak("连续浏览多条岗位后自然休整", breakMs, shouldStop, statusCb);
        }

        public synchronized boolean recordDeliveryAndMaybeBreak(BooleanSupplier shouldStop, Consumer<String> statusCb) {
            deliveriesSinceBreak++;
            if (deliveriesSinceBreak < nextDeliveryThreshold) {
                return false;
            }
            deliveriesSinceBreak = 0;
            nextDeliveryThreshold = rollDeliveryThreshold(preset);
            long breakMs = sampleBreakMillis(preset, true);
            return executeBreak("阶段性投递后自动冷却休整", breakMs, shouldStop, statusCb);
        }

        private boolean executeBreak(String reason, long breakMs, BooleanSupplier shouldStop, Consumer<String> statusCb) {
            if (shouldStop != null && shouldStop.getAsBoolean()) return false;
            long sec = Math.max(1L, Math.round(breakMs / 1000.0));
            String msg = String.format("[类人护号节律] %s %d 秒以降低风控风险（可随时点停止）…", reason, sec);
            log.info(msg);
            if (statusCb != null) {
                try { statusCb.accept(msg); } catch (Exception ignored) {}
            }
            return interruptibleSleepMillis(breakMs, shouldStop);
        }

        private static int rollCardThreshold(DeliverySafetyGuard.PacePreset p) {
            ThreadLocalRandom rng = ThreadLocalRandom.current();
            return switch (p) {
                case RECOVERY -> rng.nextInt(6, 10);      // 6–9 张
                case CONSERVATIVE -> rng.nextInt(10, 14); // 10–13 张
                case FAST -> rng.nextInt(16, 22);         // 16–21 张
                default -> rng.nextInt(12, 17);           // 12–16 张
            };
        }

        private static int rollDeliveryThreshold(DeliverySafetyGuard.PacePreset p) {
            ThreadLocalRandom rng = ThreadLocalRandom.current();
            return switch (p) {
                case RECOVERY -> rng.nextInt(2, 5);       // 2–4 次投递
                case CONSERVATIVE -> rng.nextInt(4, 7);   // 4–6 次投递
                case FAST -> rng.nextInt(7, 11);          // 7–10 次投递
                default -> rng.nextInt(5, 8);             // 5–7 次投递
            };
        }

        private static long sampleBreakMillis(DeliverySafetyGuard.PacePreset p, boolean isDeliveryBreak) {
            long minMs;
            long maxMs;
            if (isDeliveryBreak) {
                minMs = switch (p) {
                    case RECOVERY -> 65_000L;
                    case CONSERVATIVE -> 42_000L;
                    case FAST -> 16_000L;
                    default -> 28_000L;
                };
                maxMs = switch (p) {
                    case RECOVERY -> 130_000L;
                    case CONSERVATIVE -> 90_000L;
                    case FAST -> 34_000L;
                    default -> 60_000L;
                };
            } else {
                minMs = switch (p) {
                    case RECOVERY -> 40_000L;
                    case CONSERVATIVE -> 24_000L;
                    case FAST -> 10_000L;
                    default -> 16_000L;
                };
                maxMs = switch (p) {
                    case RECOVERY -> 90_000L;
                    case CONSERVATIVE -> 55_000L;
                    case FAST -> 22_000L;
                    default -> 36_000L;
                };
            }
            return sampleHumanDelayMillis(minMs, maxMs);
        }

        public int getNextCardThreshold() { return nextCardThreshold; }
        public int getNextDeliveryThreshold() { return nextDeliveryThreshold; }
    }
}
