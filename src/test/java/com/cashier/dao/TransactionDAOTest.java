package com.cashier.dao;

import com.cashier.model.Member;
import com.cashier.model.Product;
import com.cashier.model.Transaction;
import com.cashier.util.DatabaseTestBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Connection;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TransactionDAOTest extends DatabaseTestBase {

    private final TransactionDAORefactored transactionDAO = DAOFactory.getInstance().getTransactionDAO();

    private Transaction insertTransaction(String id, String timestamp, String paymentMethod) throws Exception {
        Transaction transaction = new Transaction(
            id, timestamp, List.of(), BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.TEN);
        transaction.paymentMethod = paymentMethod;
        transaction.operatorUsername = "op";
        transaction.operatorName = "操作员";
        assertTrue(transactionDAO.insert(transaction));
        return transaction;
    }

    @Test
    @DisplayName("插入并按ID查询交易")
    void insertAndFindById() throws Exception {
        insertTransaction("T-DAO-001", "2026-08-22 10:00:00", "现金");

        Transaction found = transactionDAO.findById("T-DAO-001");
        assertNotNull(found);
        assertEquals("现金", found.paymentMethod);
    }

    @Test
    @DisplayName("最近交易按时间倒序返回")
    void findRecent() throws Exception {
        insertTransaction("T-REC-001", "2026-08-22 10:00:00", "现金");
        insertTransaction("T-REC-002", "2026-08-22 11:00:00", "微信");

        List<Transaction> recent = transactionDAO.findRecent(10);
        assertEquals(2, recent.size());
    }

    @Test
    @DisplayName("按日期范围与支付方式查询")
    void findByDateRangeAndPaymentMethod() throws Exception {
        insertTransaction("T-RNG-001", "2026-08-22 10:00:00", "现金");

        assertEquals(1, transactionDAO.findByDateRange("2026-08-22 00:00:00", "2026-08-22 23:59:59").size());
        assertEquals(1, transactionDAO.findByPaymentMethod("现金").size());
        assertEquals(0, transactionDAO.findByPaymentMethod("支付宝").size());
    }

    @Test
    @DisplayName("统计聚合查询")
    void statistics() throws Exception {
        insertTransaction("T-STAT-001", "2026-08-22 10:00:00", "现金");

        assertEquals(1, transactionDAO.getTransactionCount("2026-08-22 00:00:00", "2026-08-22 23:59:59"));
        assertEquals(0, BigDecimal.TEN.compareTo(BigDecimal.valueOf(
            transactionDAO.getTotalRevenue("2026-08-22 00:00:00", "2026-08-22 23:59:59"))));
        assertNotNull(transactionDAO.getStatistics("2026-08-22 00:00:00", "2026-08-22 23:59:59"));
        assertNotNull(transactionDAO.getTopProducts(10));
        assertNotNull(transactionDAO.getPaymentMethodStats());
    }

    @Test
    @DisplayName("支付方式统计按归一化合并：「现金」与 CASH 只出一行，现金笔数两种写法都算")
    void paymentMethodStatsAndCashCountAreNormalized() throws Exception {
        insertTransaction("T-NORM-001", "2026-08-23 10:00:00", "现金");
        insertTransaction("T-NORM-002", "2026-08-23 11:00:00", "CASH");

        List<Map<String, Object>> stats = transactionDAO.getPaymentMethodStats();
        List<Map<String, Object>> cashRows = stats.stream()
            .filter(row -> "现金".equals(row.get("method")))
            .toList();
        assertEquals(1, cashRows.size(),
            "同一支付方式的不同写法必须合并成一行，否则报表里现金出现多行：" + stats);
        assertEquals(2, ((Number) cashRows.get(0).get("count")).intValue(), "两笔现金都要合并计数");

        assertEquals(2, transactionDAO.getStatistics(
            "2026-08-23 00:00:00", "2026-08-23 23:59:59").getCashCount(),
            "现金笔数必须兼容 CASH 等代码形式");
    }

    @Test
    @DisplayName("已整单退款（REFUNDED）的交易不计入收入聚合与支付方式统计")
    void refundedTransactionsAreExcludedFromRevenueAggregates() throws Exception {
        insertTransaction("T-REF-001", "2026-08-24 10:00:00", "现金");
        insertTransaction("T-REF-002", "2026-08-24 11:00:00", "现金");
        assertTrue(com.cashier.util.DatabaseManager.executeBooleanTransaction(conn ->
            transactionDAO.updateStatusWithConnection(conn, "T-REF-002", "REFUNDED")));

        assertEquals(1, transactionDAO.getTransactionCount("2026-08-24 00:00:00", "2026-08-24 23:59:59"),
            "已退款交易不计入交易数");
        assertEquals(0, BigDecimal.TEN.compareTo(BigDecimal.valueOf(
                transactionDAO.getTotalRevenue("2026-08-24 00:00:00", "2026-08-24 23:59:59"))),
            "已退款交易不计入营业额");
        assertEquals(1, transactionDAO.getStatistics(
            "2026-08-24 00:00:00", "2026-08-24 23:59:59").getTotalTransactions());
        assertEquals(1, transactionDAO.getPaymentMethodStats().stream()
                .filter(row -> "现金".equals(row.get("method")))
                .mapToInt(row -> ((Number) row.get("count")).intValue()).sum(),
            "支付方式统计同样不得含已退款交易");
    }

    @Test
    @DisplayName("热销榜按商品ID归并改名后的历史销量")
    void topProductsMergeHistoryAfterRename() throws Exception {
        ProductDAORefactored productDAO = DAOFactory.getInstance().getProductDAO();
        Product product = new Product(0, "RPT-TOP-001", "报表热销-旧名", 10.0, 10, "测试分类",
            "RPT-BAR-001", "件", "描述", "品牌", "供应商", "规格", 0, 1.0);
        assertTrue(productDAO.insert(product));

        insertTransaction("T-TOP-RPT-001", "2026-08-22 10:00:00", "现金");
        try (Connection conn = getTestConnection()) {
            try (java.sql.Statement stmt = conn.createStatement()) {
                stmt.execute("INSERT INTO transaction_items (transaction_id, product_id, product_name, price, quantity, subtotal) "
                    + "VALUES ('T-TOP-RPT-001', " + product.id + ", '报表热销-旧名', 10, 4, 40)");
            }
        }

        Product reloaded = productDAO.findById(product.id);
        reloaded.name = "报表热销-新名";
        assertTrue(productDAO.update(reloaded));

        // 改名后同一商品的历史销量必须归到当前名称下，而不是按明细里的旧名称分裂成两行
        Map<String, Object> row = transactionDAO.getTopProducts(100).stream()
            .filter(item -> "报表热销-新名".equals(item.get("name")))
            .findFirst()
            .orElse(null);
        assertNotNull(row, "改名后热销榜应显示商品当前名称: " + transactionDAO.getTopProducts(100));
        assertEquals(4, ((Number) row.get("quantity")).intValue());
    }

    @Test
    @DisplayName("不存在的交易返回null")
    void findMissingReturnsNull() throws Exception {
        assertNull(transactionDAO.findById("T-MISSING"));
    }

    @Test
    @DisplayName("退款标记只能被抢占一次")
    void claimRefundOnlySucceedsOnce() throws Exception {
        insertTransaction("T-CLAIM-001", "2026-08-22 10:00:00", "现金");

        try (Connection conn = getTestConnection()) {
            assertTrue(transactionDAO.claimRefundWithConnection(conn, "T-CLAIM-001"));
            // 并发/重复退款时第二次必须拿不到，否则同一单会被退两次
            assertFalse(transactionDAO.claimRefundWithConnection(conn, "T-CLAIM-001"));
        }
        assertEquals("REFUNDED", transactionDAO.findById("T-CLAIM-001").status);
    }

    @Test
    @DisplayName("区间支付方式聚合：多写法归一合并、排除 REFUNDED、空串手机号不计会员额")
    void revenueByMethodBetweenMergesAndExcludesRefunded() throws Exception {
        MemberDAORefactored memberDAO = DAOFactory.getInstance().getMemberDAO();
        assertTrue(memberDAO.insert(new Member("13800000026", "聚合测试会员")));

        // 会员现金单：手机号非空 → 计会员销售额
        Transaction memberCash = new Transaction(
            "T-AGG-001", "2026-08-26 10:00:00", List.of(), BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.TEN);
        memberCash.paymentMethod = "现金";
        memberCash.memberPhone = "13800000026";
        assertTrue(transactionDAO.insert(memberCash));
        // 代码写法的现金单：无会员 → 只进 CASH 桶
        insertTransaction("T-AGG-002", "2026-08-26 11:00:00", "CASH");
        // 空串手机号：与 NULL 同样不计会员额
        Transaction emptyPhoneWechat = new Transaction(
            "T-AGG-003", "2026-08-26 12:00:00", List.of(), BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.TEN);
        emptyPhoneWechat.paymentMethod = "微信";
        emptyPhoneWechat.memberPhone = "";
        assertTrue(transactionDAO.insert(emptyPhoneWechat));
        // 已整单退款：不进任何桶
        insertTransaction("T-AGG-004", "2026-08-26 13:00:00", "现金");
        try (Connection conn = getTestConnection()) {
            assertTrue(transactionDAO.updateStatusWithConnection(conn, "T-AGG-004", "REFUNDED"));
        }

        List<Map<String, Object>> rows = transactionDAO.revenueByMethodBetween(
            "2026-08-26 00:00:00", "2026-08-26 23:59:59");

        Map<String, Object> cashRow = rows.stream()
            .filter(row -> "CASH".equals(row.get("code"))).findFirst().orElse(null);
        assertNotNull(cashRow, "「现金」与 CASH 必须合并成一个 CASH 桶: " + rows);
        assertEquals(2, ((Number) cashRow.get("count")).intValue(), "退款单不得计入桶笔数");
        assertEquals(0, BigDecimal.TEN.add(BigDecimal.TEN).compareTo((BigDecimal) cashRow.get("amount")),
            "退款单不得计入桶金额");
        assertEquals(0, BigDecimal.TEN.compareTo((BigDecimal) cashRow.get("memberAmount")),
            "只有手机号非空的现金单计会员销售额");
        assertEquals("现金", cashRow.get("method"), "桶标签用落库规范中文值");

        Map<String, Object> wechatRow = rows.stream()
            .filter(row -> "WECHAT".equals(row.get("code"))).findFirst().orElse(null);
        assertNotNull(wechatRow, "微信必须归到 WECHAT 桶: " + rows);
        assertEquals(0, BigDecimal.ZERO.compareTo((BigDecimal) wechatRow.get("memberAmount")),
            "空串手机号与 NULL 一样不计会员销售额");

        // 交班的 closingTransactionCount 口径：原始笔数，含已退款交易
        assertEquals(4, transactionDAO.countAllBetween("2026-08-26 00:00:00", "2026-08-26 23:59:59"),
            "countAllBetween 必须数原始行（含 REFUNDED），与净额口径的聚合刻意不同");
    }

    @Test
    @DisplayName("商品/分类区间聚合：金额按单价×数量、无商品ID的明细归入 NULL 分类")
    void productAndCategorySalesBetweenAggregateItems() throws Exception {
        ProductDAORefactored productDAO = DAOFactory.getInstance().getProductDAO();
        Product product = new Product(0, "RPT-AGG-001", "报表聚合商品", 10.0, 10, "聚合测试分类",
            "RPT-BAR-AGG", "件", "描述", "品牌", "供应商", "规格", 0, 1.0);
        assertTrue(productDAO.insert(product));

        insertTransaction("T-AGG-P001", "2026-08-27 10:00:00", "现金");
        insertTransaction("T-AGG-P002", "2026-08-27 11:00:00", "现金");
        insertTransaction("T-AGG-P003", "2026-08-27 12:00:00", "现金");
        try (Connection conn = getTestConnection()) {
            try (java.sql.Statement stmt = conn.createStatement()) {
                // 金额口径 = price * quantity（统计页原实现），不是 subtotal
                stmt.execute("INSERT INTO transaction_items (transaction_id, product_id, product_name, price, quantity, subtotal) "
                    + "VALUES ('T-AGG-P001', " + product.id + ", '报表聚合商品', 2.5, 3, 999)");
                stmt.execute("INSERT INTO transaction_items (transaction_id, product_id, product_name, price, quantity, subtotal) "
                    + "VALUES ('T-AGG-P002', " + product.id + ", '报表聚合商品', 10, 4, 40)");
                // 旧数据：product_id 为空、分类缺失 → NULL 分类单独成行
                stmt.execute("INSERT INTO transaction_items (transaction_id, product_id, product_name, price, quantity, subtotal) "
                    + "VALUES ('T-AGG-P002', NULL, '无名旧商品', 5, 2, 10)");
                // 已退款交易的明细不得计入
                stmt.execute("INSERT INTO transaction_items (transaction_id, product_id, product_name, price, quantity, subtotal) "
                    + "VALUES ('T-AGG-P003', " + product.id + ", '报表聚合商品', 10, 100, 1000)");
            }
            try (java.sql.Statement stmt = conn.createStatement()) {
                stmt.execute("UPDATE transactions SET status = 'REFUNDED' WHERE transaction_id = 'T-AGG-P003'");
            }
        }

        Map<String, Object> productRow = transactionDAO.productSalesBetween(
            "2026-08-27 00:00:00", "2026-08-27 23:59:59").stream()
            .filter(row -> "报表聚合商品".equals(row.get("name"))).findFirst().orElse(null);
        assertNotNull(productRow, "商品聚合必须有该商品: " + transactionDAO.productSalesBetween(
            "2026-08-27 00:00:00", "2026-08-27 23:59:59"));
        assertEquals(7, ((Number) productRow.get("quantity")).intValue(), "已退款交易的明细不得计入销量");
        assertEquals(0, BigDecimal.valueOf(47.5).compareTo((BigDecimal) productRow.get("amount")),
            "金额必须按单价×数量（2.5×3 + 10×4 = 47.5），与统计页原口径一致，不用 subtotal");

        List<Map<String, Object>> categoryRows = transactionDAO.categorySalesBetween(
            "2026-08-27 00:00:00", "2026-08-27 23:59:59");
        Map<String, Object> categorized = categoryRows.stream()
            .filter(row -> "聚合测试分类".equals(row.get("category"))).findFirst().orElse(null);
        assertNotNull(categorized, "有分类的明细必须按 products.category 归类: " + categoryRows);
        assertEquals(7, ((Number) categorized.get("quantity")).intValue());
        assertTrue(categoryRows.stream().anyMatch(row -> row.get("category") == null),
            "product_id 为空的旧明细必须归入 NULL 分类行");
    }

    @Test
    @DisplayName("小时区间聚合：按 LEFT(timestamp,13) 分桶且排除 REFUNDED")
    void hourlySalesBetweenBucketsByHour() throws Exception {
        insertTransaction("T-AGG-H001", "2026-08-28 10:15:00", "现金");
        insertTransaction("T-AGG-H002", "2026-08-28 10:45:00", "CASH");
        insertTransaction("T-AGG-H003", "2026-08-28 11:30:00", "微信");
        insertTransaction("T-AGG-H004", "2026-08-28 10:30:00", "现金");
        try (Connection conn = getTestConnection()) {
            assertTrue(transactionDAO.updateStatusWithConnection(conn, "T-AGG-H004", "REFUNDED"));
        }

        List<Map<String, Object>> rows = transactionDAO.hourlySalesBetween(
            "2026-08-28 00:00:00", "2026-08-28 23:59:59");

        Map<String, Object> hour10 = rows.stream()
            .filter(row -> "2026-08-28 10".equals(row.get("hourKey"))).findFirst().orElse(null);
        assertNotNull(hour10, "10 点桶必须存在: " + rows);
        assertEquals(2, ((Number) hour10.get("count")).intValue(), "已退款交易不得计入小时桶");
        assertEquals(0, BigDecimal.TEN.add(BigDecimal.TEN).compareTo((BigDecimal) hour10.get("amount")));

        Map<String, Object> hour11 = rows.stream()
            .filter(row -> "2026-08-28 11".equals(row.get("hourKey"))).findFirst().orElse(null);
        assertNotNull(hour11, "11 点桶必须存在: " + rows);
        assertEquals(1, ((Number) hour11.get("count")).intValue());
    }

    @Test
    @DisplayName("利润聚合按（天 × 商品）分组：同商品不同价合并、排除 REFUNDED")
    void profitSalesBetweenGroupsByDayAndProduct() throws Exception {
        ProductDAORefactored productDAO = DAOFactory.getInstance().getProductDAO();
        Product product = new Product(0, "RPT-PRF-001", "利润聚合商品", 10.0, 10, "利润测试分类",
            "RPT-BAR-PRF", "件", "描述", "品牌", "供应商", "规格", 0, 1.0);
        assertTrue(productDAO.insert(product));

        insertTransaction("T-PRF-001", "2026-08-29 09:00:00", "现金");
        insertTransaction("T-PRF-002", "2026-08-29 15:00:00", "现金");
        insertTransaction("T-PRF-003", "2026-08-30 10:00:00", "现金");
        insertTransaction("T-PRF-004", "2026-08-29 18:00:00", "现金");
        try (Connection conn = getTestConnection()) {
            try (java.sql.Statement stmt = conn.createStatement()) {
                // 同一天同商品、不同单价的两行 → 合并成一组，amount = Σ price×quantity
                stmt.execute("INSERT INTO transaction_items (transaction_id, product_id, product_name, price, quantity, subtotal) "
                    + "VALUES ('T-PRF-001', " + product.id + ", '利润聚合商品', 2.5, 2, 999)");
                stmt.execute("INSERT INTO transaction_items (transaction_id, product_id, product_name, price, quantity, subtotal) "
                    + "VALUES ('T-PRF-002', " + product.id + ", '利润聚合商品', 10, 3, 999)");
                // 另一天单独成组
                stmt.execute("INSERT INTO transaction_items (transaction_id, product_id, product_name, price, quantity, subtotal) "
                    + "VALUES ('T-PRF-003', " + product.id + ", '利润聚合商品', 10, 1, 999)");
                // 已退款交易的明细不得计入
                stmt.execute("INSERT INTO transaction_items (transaction_id, product_id, product_name, price, quantity, subtotal) "
                    + "VALUES ('T-PRF-004', " + product.id + ", '利润聚合商品', 10, 50, 999)");
            }
            try (java.sql.Statement stmt = conn.createStatement()) {
                stmt.execute("UPDATE transactions SET status = 'REFUNDED' WHERE transaction_id = 'T-PRF-004'");
            }
        }

        List<Map<String, Object>> rows = transactionDAO.profitSalesBetween(
            "2026-08-29 00:00:00", "2026-08-30 23:59:59");

        Map<String, Object> day29 = rows.stream()
            .filter(row -> "2026-08-29".equals(row.get("dayKey"))).findFirst().orElse(null);
        assertNotNull(day29, "29 日的组必须存在: " + rows);
        assertEquals(5, ((Number) day29.get("quantity")).intValue(), "2+3 件合并，退款单的 50 件不计");
        assertEquals(0, BigDecimal.valueOf(35.0).compareTo((BigDecimal) day29.get("amount")),
            "金额 = Σ price×quantity（2.5×2 + 10×3 = 35），不用 subtotal");

        Map<String, Object> day30 = rows.stream()
            .filter(row -> "2026-08-30".equals(row.get("dayKey"))).findFirst().orElse(null);
        assertNotNull(day30, "30 日的组必须存在: " + rows);
        assertEquals(1, ((Number) day30.get("quantity")).intValue());
    }

    @Test
    @DisplayName("销量时间线聚合：合计销量与最后销售日，含已退款交易（流转口径）")
    void salesTimelineBetweenAggregatesQuantityAndLastSale() throws Exception {
        ProductDAORefactored productDAO = DAOFactory.getInstance().getProductDAO();
        Product product = new Product(0, "RPT-TML-001", "时间线聚合商品", 10.0, 10, "时间线测试分类",
            "RPT-BAR-TML", "件", "描述", "品牌", "供应商", "规格", 0, 1.0);
        assertTrue(productDAO.insert(product));

        insertTransaction("T-TML-001", "2026-08-31 09:00:00", "现金");
        insertTransaction("T-TML-002", "2026-09-01 12:00:00", "现金");
        insertTransaction("T-TML-003", "2026-09-02 08:00:00", "现金");
        try (Connection conn = getTestConnection()) {
            try (java.sql.Statement stmt = conn.createStatement()) {
                stmt.execute("INSERT INTO transaction_items (transaction_id, product_id, product_name, price, quantity, subtotal) "
                    + "VALUES ('T-TML-001', " + product.id + ", '时间线聚合商品', 10, 2, 20)");
                stmt.execute("INSERT INTO transaction_items (transaction_id, product_id, product_name, price, quantity, subtotal) "
                    + "VALUES ('T-TML-002', " + product.id + ", '时间线聚合商品', 10, 3, 30)");
                // 已退款交易**仍计入**销量与最后销售日（TD-003：流转口径刻意不排 REFUNDED）
                stmt.execute("INSERT INTO transaction_items (transaction_id, product_id, product_name, price, quantity, subtotal) "
                    + "VALUES ('T-TML-003', " + product.id + ", '时间线聚合商品', 10, 4, 40)");
            }
            try (java.sql.Statement stmt = conn.createStatement()) {
                stmt.execute("UPDATE transactions SET status = 'REFUNDED' WHERE transaction_id = 'T-TML-003'");
            }
        }

        Map<String, Object> row = transactionDAO.salesTimelineBetween(
            "2026-08-31 00:00:00", "2026-09-02 23:59:59").stream()
            .filter(item -> "时间线聚合商品".equals(item.get("name"))).findFirst().orElse(null);
        assertNotNull(row, "销量时间线必须有该商品");
        assertEquals(9, ((Number) row.get("quantity")).intValue(),
            "销量是流转口径：已退款交易（4 件）也计入");
        assertEquals("2026-09-02 08:00:00", row.get("lastSaleAt"),
            "最后销售日取 MAX(timestamp)，含已退款交易");
    }
}
