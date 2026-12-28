package com.getjobs;

import org.junit.jupiter.api.Test;

import java.awt.HeadlessException;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.ClipboardOwner;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;

import static org.junit.jupiter.api.Assertions.*;

class FullDesktopLauncherActionsTest {
    @Test void noAiKeepsPreviewAvailableButRequiresTheCandidateReviewForExternalActions() {
        var schedule = java.util.Map.<String, Object>of("deliverySlots", 3, "noAiKey", true);
        var risk = java.util.Map.<String, Object>of("remainingCardClicks", 8, "remainingDeliveries", 3);
        for (boolean boss : new boolean[]{false, true}) {
            var availability = FullDesktopLauncher.platformAvailability(schedule, risk, boss);
            assertTrue(availability.preview());
            assertFalse(availability.deliver());
            assertTrue(availability.explanation().contains("本人核对"));
            var invalid = FullDesktopLauncher.platformAvailability(
                    java.util.Map.of("deliverySlots", 3, "noAiKey", false, "aiConfigError", "服务商配置异常"), risk, boss);
            assertTrue(invalid.preview());
            assertFalse(invalid.deliver());
            assertEquals("服务商配置异常", invalid.explanation());
        }
    }

    @Test void automaticTasksNameTheRealPlatformAction() {
        for (String key : new String[]{"boss", "liepin"}) {
            var action = FullDesktopLauncher.platformAction(key);
            assertEquals("自动沟通", action.label());
            assertTrue(action.effect().contains("沟通不等于简历送达"));
        }
        for (String key : new String[]{"51job", "zhilian"}) {
            var action = FullDesktopLauncher.platformAction(key);
            assertEquals("自动申请", action.label());
            assertTrue(action.effect().contains("提交职位申请"));
        }
        assertThrows(IllegalArgumentException.class, () -> FullDesktopLauncher.platformAction("unknown"));
    }

    @Test void busyClipboardDoesNotClaimSuccessAndTheSameButtonCanRetry() throws Exception {
        String sample = "synthetic-local-value";
        var clipboard = new Clipboard("in-memory") {
            private boolean busy = true;

            @Override public synchronized void setContents(Transferable contents, ClipboardOwner owner) {
                if (busy) {
                    busy = false;
                    throw new IllegalStateException(sample);
                }
                super.setContents(contents, owner);
            }
        };
        String failure = FullDesktopLauncher.copyAccessCode(sample, () -> clipboard);
        assertTrue(failure.contains("被占用"));
        assertTrue(failure.contains("「复制访问码」重试"));
        assertFalse(failure.contains("已复制"));
        assertFalse(failure.contains(sample));
        assertNull(clipboard.getContents(null));

        String success = FullDesktopLauncher.copyAccessCode(sample, () -> clipboard);
        assertEquals(sample, clipboard.getData(DataFlavor.stringFlavor));
        assertTrue(success.contains("已复制"));
        assertFalse(success.contains(sample));
    }

    @Test void missingDesktopAndPermissionErrorsGiveSafeRecoveryInstructions() {
        String sample = "synthetic-local-value";
        String headless = FullDesktopLauncher.copyAccessCode(sample, () -> { throw new HeadlessException(sample); });
        String denied = FullDesktopLauncher.copyAccessCode(sample, () -> { throw new SecurityException(sample); });
        assertTrue(headless.contains("切换到本机桌面"));
        assertTrue(denied.contains("剪贴板权限"));
        for (String feedback : new String[]{headless, denied}) {
            assertTrue(feedback.contains("复制失败"));
            assertTrue(feedback.contains("「复制访问码」重试"));
            assertFalse(feedback.contains("已复制"));
            assertFalse(feedback.contains(sample));
        }
    }
}
