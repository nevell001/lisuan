package com.cashier.notification;

import org.slf4j.Logger;
import com.cashier.util.LoggerFactoryUtil;

/**
 * 消息通知管理器。
 *
 * <p>历史上这里有完整的"队列 + 后台调度 + 监听器 + 通知列表"管线，但通知列表从未有任何 UI
 * 读取（监听器机制也已随 F12 清理删除），净效果只是把一条日志延迟 100ms——详见
 * docs/TECH_DEBT.md 的 F12。现已直接落日志：通知的实际生产者只有库存预警
 * （InventoryAlertService）。若日后要做通知中心 UI，从 git 历史可找回原管线再按需重建。</p>
 */
public class NotificationManager {
    private static final Logger logger = LoggerFactoryUtil.getLogger(NotificationManager.class);
    private static NotificationManager instance;

    private NotificationManager() {
    }

    public static synchronized NotificationManager getInstance() {
        if (instance == null) {
            instance = new NotificationManager();
        }
        return instance;
    }

    /** 记录一条系统通知（落应用日志；库存预警是当前唯一生产者）。 */
    public void sendNotification(NotificationType type, String title, String message) {
        logger.info("[通知][{}] {} - {}", type, title, message);
    }
}
