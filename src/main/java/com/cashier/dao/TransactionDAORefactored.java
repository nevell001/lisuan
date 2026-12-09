package com.cashier.dao;

import com.cashier.model.Product;
import com.cashier.model.Transaction;
import com.cashier.model.TransactionStatistics;
import com.cashier.util.LoggerFactoryUtil;
import org.slf4j.Logger;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 交易数据访问对象（重构版）
 * 实例方法 + BaseDAO 通用查询，通过 DAOFactory 获取。
 */
public class TransactionDAORefactored extends BaseDAO {
    private static final Logger logger = LoggerFactoryUtil.getLogger(TransactionDAORefactored.class);

    public boolean insert(Transaction transaction) throws SQLException {
        try {
            return executeInTransaction(conn -> insertWithConnection(conn, transaction));
        } catch (SQLException e) {
            logger.error("插入交易失败: transactionId={}", transaction.transactionId, e);
            throw e;
        }
    }

    public boolean insertWithConnection(Connection conn, Transaction transaction) throws SQLException {
        String sql = "INSERT INTO transactions (transaction_id, timestamp, total_amount, tax, final_amount, " +
            "payment_method, member_phone, operator_username, operator_name) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try (PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, transaction.transactionId);
            pstmt.setString(2, transaction.timestamp);
            pstmt.setBigDecimal(3, transaction.totalAmount);
            pstmt.setBigDecimal(4, transaction.tax);
            pstmt.setBigDecimal(5, transaction.finalAmount);
            pstmt.setString(6, transaction.paymentMethod);
            pstmt.setString(7, transaction.memberPhone != null && transaction.memberPhone.isEmpty() ? null : transaction.memberPhone);
            pstmt.setString(8, transaction.operatorUsername != null && transaction.operatorUsername.isEmpty() ? null : transaction.operatorUsername);
            pstmt.setString(9, transaction.operatorName != null && transaction.operatorName.isEmpty() ? null : transaction.operatorName);
            pstmt.executeUpdate();
        }

        String detailSql = "INSERT INTO transaction_items (transaction_id, product_id, product_code, product_name, price, quantity, subtotal) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?)";
        try (PreparedStatement pstmt = conn.prepareStatement(detailSql)) {
            for (Product item : transaction.items) {
                pstmt.setString(1, transaction.transactionId);
                pstmt.setInt(2, item.id);
                pstmt.setString(3, item.productCode);
                pstmt.setString(4, item.name);
                pstmt.setBigDecimal(5, item.price);
                pstmt.setInt(6, item.quantity);
                pstmt.setBigDecimal(7, item.price.multiply(BigDecimal.valueOf(item.quantity)));
                pstmt.addBatch();
            }
            pstmt.executeBatch();
        }
        return true;
    }

    public Transaction findById(String transactionId) throws SQLException {
        String sql = "SELECT t.transaction_id, t.timestamp, t.total_amount, t.tax, t.final_amount, t.payment_method, " +
            "t.member_phone, t.operator_username, t.status, " +
            "COALESCE(t.operator_name, u.name, t.operator_username) AS operator_name " +
            "FROM transactions t LEFT JOIN users u ON t.operator_username = u.username WHERE t.transaction_id = ?";
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, transactionId);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    Transaction transaction = mapTransaction(rs);
                    transaction.items = loadItems(transactionId);
                    return transaction;
                }
            }
        }
        return null;
    }

    private List<Product> loadItems(String transactionId) throws SQLException {
        String sql = "SELECT ti.id AS item_id, ti.product_id, ti.product_code, ti.barcode, ti.product_name, " +
            "ti.price, ti.quantity, p.category " +
            "FROM transaction_items ti LEFT JOIN products p ON ti.product_id = p.id WHERE ti.transaction_id = ?";
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, transactionId);
            try (ResultSet rs = pstmt.executeQuery()) {
                List<Product> items = new ArrayList<>();
                while (rs.next()) {
                    Product product = new Product();
                    // 行 id 必须带出来：退货的按行校验/归属靠它（F10-c）
                    product.transactionItemId = rs.getInt("item_id");
                    product.id = rs.getInt("product_id");
                    product.productCode = rs.getString("product_code");
                    product.barcode = rs.getString("barcode");
                    product.name = rs.getString("product_name");
                    product.price = rs.getBigDecimal("price");
                    product.quantity = rs.getInt("quantity");
                    product.category = rs.getString("category");
                    items.add(product);
                }
                return items;
            }
        }
    }

    private static final String JOIN_SELECT =
        "SELECT t.transaction_id, t.timestamp, t.total_amount, t.tax, t.final_amount, t.payment_method, " +
        "t.member_phone, t.operator_username, t.status, " +
        "COALESCE(t.operator_name, u.name, t.operator_username) AS operator_name, " +
        "ti.id as item_id, ti.product_id, ti.product_code, ti.barcode, ti.product_name, ti.price, ti.quantity, ti.subtotal, " +
        "p.category AS category ";

    public List<Transaction> findAll() throws SQLException {
        String sql = JOIN_SELECT +
            "FROM transactions t LEFT JOIN users u ON t.operator_username = u.username " +
            "LEFT JOIN transaction_items ti ON t.transaction_id = ti.transaction_id " +
            "LEFT JOIN products p ON ti.product_id = p.id ORDER BY t.timestamp DESC";
        return queryJoinedTransactions(sql);
    }

    public List<Transaction> findRecent(int limit) throws SQLException {
        if (limit < 1) {
            return List.of();
        }
        String sql = JOIN_SELECT +
            "FROM (SELECT transaction_id, timestamp, total_amount, tax, final_amount, payment_method, " +
            "member_phone, operator_username, operator_name, status FROM transactions ORDER BY timestamp DESC LIMIT ?) t " +
            "LEFT JOIN users u ON t.operator_username = u.username " +
            "LEFT JOIN transaction_items ti ON t.transaction_id = ti.transaction_id " +
            "LEFT JOIN products p ON ti.product_id = p.id ORDER BY t.timestamp DESC";
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, limit);
            return readJoinedTransactions(pstmt.executeQuery());
        }
    }

    public List<Transaction> findByDateRange(String startDate, String endDate) throws SQLException {
        String sql = JOIN_SELECT +
            "FROM transactions t LEFT JOIN users u ON t.operator_username = u.username " +
            "LEFT JOIN transaction_items ti ON t.transaction_id = ti.transaction_id " +
            "LEFT JOIN products p ON ti.product_id = p.id " +
            "WHERE t.timestamp BETWEEN ? AND ? ORDER BY t.timestamp DESC";
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, startDate);
            pstmt.setString(2, endDate);
            return readJoinedTransactions(pstmt.executeQuery());
        }
    }

    /**
     * 按日期范围查询交易并限制条数。
     *
     * <p>limit 作用在交易主表的子查询上（与 {@link #findRecent(int)} 同理），
     * 否则 JOIN transaction_items 后 LIMIT 会按明细行截断，返回的交易条数少于 limit。</p>
     */
    public List<Transaction> findByDateRange(String startDate, String endDate, int limit) throws SQLException {
        if (limit < 1) {
            return List.of();
        }
        String sql = JOIN_SELECT +
            "FROM (SELECT transaction_id, timestamp, total_amount, tax, final_amount, payment_method, " +
            "member_phone, operator_username, operator_name, status FROM transactions " +
            "WHERE timestamp BETWEEN ? AND ? ORDER BY timestamp DESC LIMIT ?) t " +
            "LEFT JOIN users u ON t.operator_username = u.username " +
            "LEFT JOIN transaction_items ti ON t.transaction_id = ti.transaction_id " +
            "LEFT JOIN products p ON ti.product_id = p.id ORDER BY t.timestamp DESC";
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, startDate);
            pstmt.setString(2, endDate);
            pstmt.setInt(3, limit);
            return readJoinedTransactions(pstmt.executeQuery());
        }
    }

    public List<Transaction> findByPaymentMethod(String paymentMethod) throws SQLException {
        String sql = JOIN_SELECT +
            "FROM transactions t LEFT JOIN users u ON t.operator_username = u.username " +
            "LEFT JOIN transaction_items ti ON t.transaction_id = ti.transaction_id " +
            "LEFT JOIN products p ON ti.product_id = p.id " +
            "WHERE t.payment_method = ? ORDER BY t.timestamp DESC";
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, paymentMethod);
            return readJoinedTransactions(pstmt.executeQuery());
        }
    }

    private List<Transaction> queryJoinedTransactions(String sql) throws SQLException {
        try (Connection conn = getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            return readJoinedTransactions(rs);
        }
    }

    private static List<Transaction> readJoinedTransactions(ResultSet rs) throws SQLException {
        Map<String, Transaction> transactionMap = new LinkedHashMap<>();
        while (rs.next()) {
            addJoinedTransactionRow(transactionMap, rs);
        }
        return new ArrayList<>(transactionMap.values());
    }

    public List<Map<String, Object>> getTopProducts(int limit) throws SQLException {
        if (limit < 1) {
            return List.of();
        }
        // 商品改名后仍要把历史销量归到改名后的商品上：优先按 product_id 取商品当前名称，
        // 只有 product_id 为空的旧数据才回退用明细里存的名称。
        String sql = "SELECT name, SUM(quantity) AS quantity, " +
            "COALESCE(SUM(amount), 0) AS amount FROM (" +
            "SELECT COALESCE(p.name, ti.product_name) AS name, ti.quantity AS quantity, " +
            "COALESCE(ti.subtotal, ti.price * ti.quantity) AS amount " +
            "FROM transaction_items ti " +
            "LEFT JOIN products p ON p.id = ti.product_id " +
            "WHERE ti.product_name IS NOT NULL) t " +
            "GROUP BY name ORDER BY quantity DESC LIMIT ?";
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, limit);
            try (ResultSet rs = pstmt.executeQuery()) {
                List<Map<String, Object>> products = new ArrayList<>();
                while (rs.next()) {
                    Map<String, Object> item = new HashMap<>();
                    item.put("name", rs.getString("name"));
                    item.put("quantity", rs.getInt("quantity"));
                    item.put("amount", rs.getBigDecimal("amount"));
                    products.add(item);
                }
                return products;
            }
        }
    }

    public List<Map<String, Object>> getPaymentMethodStats() throws SQLException {
        String sql = "SELECT COALESCE(payment_method, '未知') AS method, COUNT(*) AS count, " +
            "COALESCE(SUM(final_amount), 0) AS amount FROM transactions " +
            "WHERE COALESCE(status, 'NORMAL') <> 'REFUNDED' " +
            "GROUP BY COALESCE(payment_method, '未知') ORDER BY amount DESC";
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql);
             ResultSet rs = pstmt.executeQuery()) {
            // 同一支付方式的多种写法（「现金」/CASH/現金）必须合并成一行：
            // 否则报表里一种方式出现多行，前端看到的"支付方式统计"直接翻倍（TD-002）
            Map<String, Map<String, Object>> mergedByCanonical = new LinkedHashMap<>();
            while (rs.next()) {
                String raw = rs.getString("method");
                String canonical = com.cashier.util.I18nUiUtils.canonicalPaymentMethod(raw);
                Map<String, Object> item = mergedByCanonical.get(canonical);
                if (item == null) {
                    // 标签优先用落库规范中文值，保证已有的中文数据输出不变
                    String label = com.cashier.util.I18nUiUtils.storedPaymentMethod(raw);
                    item = new HashMap<>();
                    item.put("method", label != null ? label : raw);
                    item.put("count", 0);
                    item.put("amount", BigDecimal.ZERO);
                    mergedByCanonical.put(canonical, item);
                }
                item.put("count", ((Number) item.get("count")).intValue() + rs.getInt("count"));
                BigDecimal groupAmount = rs.getBigDecimal("amount");
                item.put("amount", ((BigDecimal) item.get("amount"))
                    .add(groupAmount != null ? groupAmount : BigDecimal.ZERO));
            }
            List<Map<String, Object>> methods = new ArrayList<>(mergedByCanonical.values());
            methods.sort((a, b) -> ((BigDecimal) b.get("amount")).compareTo((BigDecimal) a.get("amount")));
            return methods;
        }
    }

    public TransactionStatistics getStatistics(String startDate, String endDate) throws SQLException {
        String sql = "SELECT COUNT(*) AS total_transactions, COALESCE(SUM(final_amount), 0) AS total_amount, " +
            // 收银端写入的是中文支付方式，兼容旧数据/接口写入的代码与繁体形式
            "SUM(CASE WHEN payment_method IN ('现金', '現金', 'CASH', 'Cash') THEN 1 ELSE 0 END) AS cash_count, " +
            "SUM(CASE WHEN member_phone IS NOT NULL THEN 1 ELSE 0 END) AS member_count " +
            // 已整单退款的交易不算营业额（营业额为净额口径，见 docs/TECH_DEBT.md 的 TD-003）
            "FROM transactions WHERE timestamp BETWEEN ? AND ? AND COALESCE(status, 'NORMAL') <> 'REFUNDED'";
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, startDate);
            pstmt.setString(2, endDate);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return new TransactionStatistics(
                        rs.getInt("total_transactions"),
                        rs.getBigDecimal("total_amount"),
                        0,
                        rs.getInt("cash_count"),
                        rs.getInt("member_count"));
                }
            }
        }
        return new TransactionStatistics(0, BigDecimal.ZERO, 0, 0, 0);
    }

    public double getTotalRevenue(String startDate, String endDate) throws SQLException {
        Number total = (Number) queryScalar(
            "SELECT COALESCE(SUM(final_amount), 0) as total FROM transactions " +
                "WHERE timestamp BETWEEN ? AND ? AND COALESCE(status, 'NORMAL') <> 'REFUNDED'",
            startDate, endDate);
        return total != null ? total.doubleValue() : 0.0;
    }

    public int getTransactionCount(String startDate, String endDate) throws SQLException {
        return queryInt(
            "SELECT COUNT(*) as count FROM transactions " +
                "WHERE timestamp BETWEEN ? AND ? AND COALESCE(status, 'NORMAL') <> 'REFUNDED'",
            startDate, endDate);
    }

    public void batchInsert(List<Transaction> transactions) throws SQLException {
        try (Connection conn = getConnection()) {
            conn.setAutoCommit(false);
            try {
                String sql = "INSERT INTO transactions (transaction_id, timestamp, total_amount, tax, final_amount, " +
                    "payment_method, member_phone, operator_username, operator_name) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
                try (PreparedStatement pstmt = conn.prepareStatement(sql)) {
                    for (Transaction transaction : transactions) {
                        pstmt.setString(1, transaction.transactionId);
                        pstmt.setString(2, transaction.timestamp);
                        pstmt.setBigDecimal(3, transaction.totalAmount);
                        pstmt.setBigDecimal(4, transaction.tax);
                        pstmt.setBigDecimal(5, transaction.finalAmount);
                        pstmt.setString(6, transaction.paymentMethod);
                        String memberPhone = transaction.memberPhone;
                        if (memberPhone != null && memberPhone.trim().isEmpty()) {
                            memberPhone = null;
                        }
                        pstmt.setString(7, memberPhone);
                        pstmt.setString(8, transaction.operatorUsername);
                        pstmt.setString(9, transaction.operatorName);
                        pstmt.addBatch();
                    }
                    pstmt.executeBatch();
                }

                String detailSql = "INSERT INTO transaction_items (transaction_id, product_id, product_name, price, quantity, subtotal) " +
                    "VALUES (?, ?, ?, ?, ?, ?)";
                try (PreparedStatement pstmt = conn.prepareStatement(detailSql)) {
                    for (Transaction transaction : transactions) {
                        for (Product item : transaction.items) {
                            pstmt.setString(1, transaction.transactionId);
                            // 有商品 ID 就落库，别让新数据退化成只能按名称关联
                            if (item.id > 0) {
                                pstmt.setInt(2, item.id);
                            } else {
                                pstmt.setNull(2, Types.INTEGER);
                            }
                            pstmt.setString(3, item.name);
                            pstmt.setBigDecimal(4, item.price);
                            pstmt.setInt(5, item.quantity);
                            pstmt.setBigDecimal(6, item.price.multiply(BigDecimal.valueOf(item.quantity)));
                            pstmt.addBatch();
                        }
                    }
                    pstmt.executeBatch();
                }
                conn.commit();
            } catch (SQLException e) {
                try {
                    conn.rollback();
                } catch (SQLException ex) {
                    logger.error("事务回滚失败", ex);
                }
                throw e;
            } finally {
                try {
                    conn.setAutoCommit(true);
                } catch (SQLException e) {
                    logger.error("恢复自动提交失败", e);
                }
            }
        }
    }

    public boolean updateStatusWithConnection(Connection conn, String transactionId, String status) throws SQLException {
        try (PreparedStatement pstmt = conn.prepareStatement(
            "UPDATE transactions SET status = ? WHERE transaction_id = ?")) {
            pstmt.setString(1, status);
            pstmt.setString(2, transactionId);
            return pstmt.executeUpdate() > 0;
        }
    }

    /**
     * 原子抢占退款标记：仅当交易当前不是 REFUNDED 时才置为 REFUNDED。
     *
     * <p>用于退款幂等——并发或重复的退款请求只有一次能更新到 1 行，
     * 其余返回 false，避免同一笔交易被重复退款。</p>
     */
    public boolean claimRefundWithConnection(Connection conn, String transactionId) throws SQLException {
        try (PreparedStatement pstmt = conn.prepareStatement(
            "UPDATE transactions SET status = 'REFUNDED' WHERE transaction_id = ? AND status <> 'REFUNDED'")) {
            pstmt.setString(1, transactionId);
            return pstmt.executeUpdate() > 0;
        }
    }

    /**
     * 锁定原交易行，用于把"退货建单 + 可退量校验"放进同一事务串行化（F10）。
     *
     * <p>没有这把锁时，两个终端各自在事务外校验"已退量 + 本次 ≤ 原销量"都能通过，
     * 随后双双插入退货单——库存和钱都会被退两次。行锁让同一交易的建单排队，
     * 后到者在锁内重算时就能看到先到者已提交的台账占用。</p>
     *
     * @return 交易存在且已加锁（{@code SELECT ... FOR UPDATE}）
     */
    public boolean lockForReturnWithConnection(Connection conn, String transactionId) throws SQLException {
        try (PreparedStatement pstmt = conn.prepareStatement(
            "SELECT transaction_id FROM transactions WHERE transaction_id = ? FOR UPDATE")) {
            pstmt.setString(1, transactionId);
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next();
            }
        }
    }

    /**
     * 原交易各商品的销量基数（**按商品跨行合计**，历史数据 product_id 为空时并入 0）。
     *
     * <p>退货校验必须按商品合计，不能按明细行比较：同一商品在交易里出现多行时，
     * 按行比较会把"这一行退了 1 件"误判成"只退了这一行的量"。</p>
     */
    /**
     * 区间内**按日聚合**的有效销售（TD-029）：每天一行 `{日期, 金额合计, 笔数}`。
     *
     * <p>月报只要"每天多少钱、多少笔"，此前却把整月每一笔交易连同明细 JOIN 出来再在 Java 侧累加
     * （月报/大数据量门店很容易把堆吃满）。这里直接在 SQL 里 SUM/GROUP BY，返回行数 = 当月天数。
     * 已整单退款（{@code status='REFUNDED'}）不计营业额，与净额口径一致（TD-003）。</p>
     *
     * <p>{@code timestamp} 是 VARCHAR(50)（{@code yyyy-MM-dd HH:mm:ss}），故用 LEFT(...,10) 取日期，
     * MySQL 与 H2 行为一致。</p>
     */
    public List<Map<String, Object>> summarizeDailyBetween(String startDateTime, String endDateTime)
            throws SQLException {
        // 别名不能叫 day：H2 里 DAY 是保留字，MySQL 允许但没必要两边不一致
        String sql = "SELECT LEFT(timestamp, 10) AS day_key, COALESCE(SUM(final_amount), 0) AS amount, "
            + "COUNT(*) AS cnt FROM transactions WHERE timestamp BETWEEN ? AND ? "
            + "AND COALESCE(status, 'NORMAL') <> 'REFUNDED' "
            + "GROUP BY LEFT(timestamp, 10) ORDER BY day_key";
        List<Map<String, Object>> daily = new ArrayList<>();
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, startDateTime);
            pstmt.setString(2, endDateTime);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("day", rs.getString("day_key"));
                    row.put("amount", rs.getBigDecimal("amount"));
                    row.put("count", rs.getInt("cnt"));
                    daily.add(row);
                }
            }
        }
        return daily;
    }

    /**
     * 区间内**按支付方式聚合**的有效销售（TD-029）：每行 `{code, method, count, amount, memberAmount}`。
     *
     * <p>统计页与交班只要"每桶多少钱"，此前却把区间内每笔交易连同明细 JOIN 出来在 Java 侧累加
     * （统计页可跨任意区间，大数据量门店很容易把堆吃满）。这里直接在 SQL 里 SUM/GROUP BY，
     * 返回行数 = 归一化后的支付方式数。</p>
     *
     * <p>同一方式的多种写法（「现金」/CASH）在 DAO 内按
     * {@code I18nUiUtils.canonicalPaymentMethod} 合并成一行（与 {@link #getPaymentMethodStats()} 同一做法，
     * 归一化逻辑在 Java 侧，避免在 SQL 里复刻 locale 相关的大小写折叠）；
     * {@code code} 是归一化代码（CASH/WECHAT/...，无法识别时为原始写法），{@code method} 是展示用规范中文。</p>
     *
     * <p>会员金额要求 {@code member_phone <> ''}：历史数据存在空串手机号，Java 侧现口径不计会员销售额。
     * 已整单退款（{@code status='REFUNDED'}）不计营业额（TD-003）。</p>
     */
    public List<Map<String, Object>> revenueByMethodBetween(String startDateTime, String endDateTime)
            throws SQLException {
        String sql = "SELECT COALESCE(payment_method, '') AS method, COUNT(*) AS cnt, "
            + "COALESCE(SUM(final_amount), 0) AS amount, "
            + "COALESCE(SUM(CASE WHEN member_phone IS NOT NULL AND member_phone <> '' "
            + "THEN final_amount ELSE 0 END), 0) AS member_amount "
            + "FROM transactions WHERE timestamp BETWEEN ? AND ? "
            + "AND COALESCE(status, 'NORMAL') <> 'REFUNDED' "
            + "GROUP BY COALESCE(payment_method, '')";
        // 同一支付方式的多种写法（「现金」/CASH/現金）合并成一行，否则一种方式出现多行（TD-002）
        Map<String, Map<String, Object>> mergedByCanonical = new LinkedHashMap<>();
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, startDateTime);
            pstmt.setString(2, endDateTime);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    String raw = rs.getString("method");
                    String canonical = com.cashier.util.I18nUiUtils.canonicalPaymentMethod(raw);
                    Map<String, Object> item = mergedByCanonical.get(canonical);
                    if (item == null) {
                        String label = com.cashier.util.I18nUiUtils.storedPaymentMethod(raw);
                        item = new LinkedHashMap<>();
                        item.put("code", canonical);
                        item.put("method", label != null ? label : raw);
                        item.put("count", 0);
                        item.put("amount", BigDecimal.ZERO);
                        item.put("memberAmount", BigDecimal.ZERO);
                        mergedByCanonical.put(canonical, item);
                    }
                    item.put("count", ((Number) item.get("count")).intValue() + rs.getInt("cnt"));
                    BigDecimal groupAmount = rs.getBigDecimal("amount");
                    item.put("amount", ((BigDecimal) item.get("amount"))
                        .add(groupAmount != null ? groupAmount : BigDecimal.ZERO));
                    BigDecimal groupMember = rs.getBigDecimal("member_amount");
                    item.put("memberAmount", ((BigDecimal) item.get("memberAmount"))
                        .add(groupMember != null ? groupMember : BigDecimal.ZERO));
                }
            }
        }
        List<Map<String, Object>> rows = new ArrayList<>(mergedByCanonical.values());
        rows.sort((a, b) -> ((BigDecimal) b.get("amount")).compareTo((BigDecimal) a.get("amount")));
        return rows;
    }

    /**
     * 区间内的**原始交易笔数**（TD-029）：不做任何状态过滤。
     *
     * <p>交班的 {@code closingTransactionCount} 口径是"本班次落了多少笔交易"，含已整单退款（REFUNDED）
     * 的原始行数——与 {@link #getTransactionCount(String, String)}（净额口径）刻意不同，勿混用。</p>
     */
    public int countAllBetween(String startDateTime, String endDateTime) throws SQLException {
        Number count = (Number) queryScalar(
            "SELECT COUNT(*) FROM transactions WHERE timestamp BETWEEN ? AND ?",
            startDateTime, endDateTime);
        return count != null ? count.intValue() : 0;
    }

    /**
     * 区间内**按商品聚合**的有效销量与销售额（TD-029）：统计页商品榜的 SQL 版。
     *
     * <p>口径与原内存聚合逐位一致：按明细里落库的 {@code product_name} 分组（统计页不看改名后的当前名）；
     * 金额是 {@code price * quantity}（单价×数量），**不是** subtotal——统计页原实现就是两者相乘。</p>
     */
    public List<Map<String, Object>> productSalesBetween(String startDateTime, String endDateTime)
            throws SQLException {
        String sql = "SELECT ti.product_name AS name, COALESCE(SUM(ti.quantity), 0) AS quantity, "
            + "COALESCE(SUM(ti.price * ti.quantity), 0) AS amount "
            + "FROM transaction_items ti "
            + "JOIN transactions t ON ti.transaction_id = t.transaction_id "
            + "WHERE ti.product_name IS NOT NULL "
            + "AND t.timestamp BETWEEN ? AND ? "
            + "AND COALESCE(t.status, 'NORMAL') <> 'REFUNDED' "
            + "GROUP BY ti.product_name ORDER BY quantity DESC";
        return executeSalesRowsQuery(sql, startDateTime, endDateTime, "name", "quantity", "amount");
    }

    /**
     * 区间内**按商品分类聚合**的有效销量与销售额（TD-029）：统计页分类表的 SQL 版。
     *
     * <p>分类来自 {@code products.category}（LEFT JOIN，明细没有商品 ID 或商品已删时为 NULL），
     * NULL 原样返回——"未分类"的 i18n 文案映射留在控制器，DAO 不掺语言。</p>
     */
    public List<Map<String, Object>> categorySalesBetween(String startDateTime, String endDateTime)
            throws SQLException {
        String sql = "SELECT p.category AS category, COALESCE(SUM(ti.quantity), 0) AS quantity, "
            + "COALESCE(SUM(ti.price * ti.quantity), 0) AS amount "
            + "FROM transaction_items ti "
            + "JOIN transactions t ON ti.transaction_id = t.transaction_id "
            + "LEFT JOIN products p ON p.id = ti.product_id "
            + "WHERE ti.product_name IS NOT NULL "
            + "AND t.timestamp BETWEEN ? AND ? "
            + "AND COALESCE(t.status, 'NORMAL') <> 'REFUNDED' "
            + "GROUP BY p.category ORDER BY amount DESC";
        return executeSalesRowsQuery(sql, startDateTime, endDateTime, "category", "quantity", "amount");
    }

    /**
     * 区间内**按小时聚合**的有效销售（TD-029）：统计页时段表的 SQL 版，每行 `{hour_key, 笔数, 金额}`。
     *
     * <p>{@code hour_key} 是 {@code LEFT(timestamp, 13)}（"yyyy-MM-dd HH"），调用方截末两位转小时；
     * 格式损坏的时间戳会得到无法解析的键，由调用方按"解析失败跳过"处理——与原内存聚合的
     * parse-fail-skip 等价。LEFT(...) 与 {@link #summarizeDailyBetween(String, String)} 同一模式，
     * MySQL 与 H2 行为一致。</p>
     */
    public List<Map<String, Object>> hourlySalesBetween(String startDateTime, String endDateTime)
            throws SQLException {
        String sql = "SELECT LEFT(timestamp, 13) AS hour_key, COUNT(*) AS cnt, "
            + "COALESCE(SUM(final_amount), 0) AS amount "
            + "FROM transactions WHERE timestamp BETWEEN ? AND ? "
            + "AND COALESCE(status, 'NORMAL') <> 'REFUNDED' "
            + "GROUP BY LEFT(timestamp, 13) ORDER BY hour_key";
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, startDateTime);
            pstmt.setString(2, endDateTime);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("hourKey", rs.getString("hour_key"));
                    row.put("count", rs.getInt("cnt"));
                    row.put("amount", rs.getBigDecimal("amount"));
                    rows.add(row);
                }
            }
        }
        return rows;
    }

    /**
     * 区间内**按（天 × 商品）聚合**的有效销售（TD-029 后续批次）：利润报表专用，
     * 每行 `{dayKey, name, quantity, amount}`。
     *
     * <p>利润报表要"每日 × 每商品"的收入与数量（成本按商品解析），此前把区间内每笔交易连同明细
     * 全量物化到内存再逐行累加；这里直接 GROUP BY 到 (天, 商品) 粒度，
     * 行数 = 天数 × 当天售出商品数，与交易笔数解耦。已整单退款（REFUNDED）不计利润（TD-003）。</p>
     *
     * <p>金额口径 = {@code SUM(price * quantity)}（单价×数量，与统计页一致，不用 subtotal）。
     * 可接受的边界差异（相对旧的逐行物化）：① {@code price} 为 NULL 的行在此被 SUM 静默跳过
     * （列有 NOT NULL 约束，仅防御）；② 损坏时间戳原来 parse 失败跳过整笔，现在按字符串 BETWEEN
     * 纳入、落在键形异常的分组里；③ SQL SUM(DECIMAL) 比逐行 double 累加更精确（差异 ≤1e-13，
     * 展示层 {@code %.2f} 无差异）。</p>
     */
    public List<Map<String, Object>> profitSalesBetween(String startDateTime, String endDateTime)
            throws SQLException {
        String sql = "SELECT LEFT(t.timestamp, 10) AS day_key, ti.product_name AS name, "
            + "COALESCE(SUM(ti.quantity), 0) AS quantity, "
            + "COALESCE(SUM(ti.price * ti.quantity), 0) AS amount "
            + "FROM transaction_items ti "
            + "JOIN transactions t ON ti.transaction_id = t.transaction_id "
            + "WHERE ti.product_name IS NOT NULL "
            + "AND t.timestamp BETWEEN ? AND ? "
            + "AND COALESCE(t.status, 'NORMAL') <> 'REFUNDED' "
            + "GROUP BY LEFT(t.timestamp, 10), ti.product_name ORDER BY day_key, name";
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, startDateTime);
            pstmt.setString(2, endDateTime);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("dayKey", rs.getString("day_key"));
                    row.put("name", rs.getString("name"));
                    row.put("quantity", rs.getInt("quantity"));
                    row.put("amount", rs.getBigDecimal("amount"));
                    rows.add(row);
                }
            }
        }
        return rows;
    }

    /**
     * 区间内**按商品聚合的销量与最后销售日**（TD-029 后续批次）：库存报表的周转/滞销输入，
     * 每行 `{name, quantity, lastSaleAt}`。
     *
     * <p>**刻意不排除已整单退款（REFUNDED）交易**：库存报表的销量/周转/库龄属"卖出去多少"的
     * 流转口径（TD-003 有意保留，与热销榜 {@link #getTopProducts(int)} 一致），
     * 与营收类聚合（净额口径）刻意不同。</p>
     *
     * <p>{@code lastSaleAt} 用 {@code MAX(timestamp)}：{@code timestamp} 是统一格式的
     * VARCHAR（{@code yyyy-MM-dd HH:mm:ss}），字符串序 = 时间序，与原先"逐行 parse 后比 isAfter"
     * 等价。</p>
     */
    public List<Map<String, Object>> salesTimelineBetween(String startDateTime, String endDateTime)
            throws SQLException {
        String sql = "SELECT ti.product_name AS name, COALESCE(SUM(ti.quantity), 0) AS quantity, "
            + "MAX(t.timestamp) AS last_sale "
            + "FROM transaction_items ti "
            + "JOIN transactions t ON ti.transaction_id = t.transaction_id "
            + "WHERE ti.product_name IS NOT NULL "
            + "AND t.timestamp BETWEEN ? AND ? "
            + "GROUP BY ti.product_name ORDER BY quantity DESC";
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, startDateTime);
            pstmt.setString(2, endDateTime);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("name", rs.getString("name"));
                    row.put("quantity", rs.getInt("quantity"));
                    row.put("lastSaleAt", rs.getString("last_sale"));
                    rows.add(row);
                }
            }
        }
        return rows;
    }

    /** 商品/分类聚合共用的行装配（键名不同，结构一致）。 */
    private List<Map<String, Object>> executeSalesRowsQuery(String sql, String startDateTime, String endDateTime,
                                                            String labelKey, String quantityKey, String amountKey)
            throws SQLException {
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, startDateTime);
            pstmt.setString(2, endDateTime);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put(labelKey, rs.getString(labelKey));
                    row.put(quantityKey, rs.getInt(quantityKey));
                    row.put(amountKey, rs.getBigDecimal(amountKey));
                    rows.add(row);
                }
            }
        }
        return rows;
    }

    /** 原交易每**行**的销售数量（行 id → 数量），供 F10-c 的行级可退量校验。 */
    public Map<Integer, Integer> findItemQuantitiesByLineWithConnection(Connection conn, String transactionId)
            throws SQLException {
        Map<Integer, Integer> quantities = new HashMap<>();
        String sql = "SELECT id, quantity FROM transaction_items WHERE transaction_id = ?";
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, transactionId);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    quantities.put(rs.getInt("id"), rs.getInt("quantity"));
                }
            }
        }
        return quantities;
    }

    public Map<Integer, Integer> sumItemQuantitiesByProductWithConnection(Connection conn, String transactionId)
            throws SQLException {
        Map<Integer, Integer> quantities = new HashMap<>();
        String sql = "SELECT COALESCE(product_id, 0) AS pid, SUM(quantity) AS qty FROM transaction_items "
            + "WHERE transaction_id = ? GROUP BY COALESCE(product_id, 0)";
        try (PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, transactionId);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    quantities.put(rs.getInt("pid"), rs.getInt("qty"));
                }
            }
        }
        return quantities;
    }

    private static void addJoinedTransactionRow(Map<String, Transaction> transactionMap, ResultSet rs) throws SQLException {
        String transactionId = rs.getString("transaction_id");
        Transaction transaction = transactionMap.get(transactionId);
        if (transaction == null) {
            transaction = mapTransaction(rs);
            transactionMap.put(transactionId, transaction);
        }
        addJoinedItem(transaction, rs);
    }

    private static Transaction mapTransaction(ResultSet rs) throws SQLException {
        Transaction transaction = new Transaction();
        transaction.transactionId = rs.getString("transaction_id");
        transaction.timestamp = rs.getString("timestamp");
        transaction.totalAmount = rs.getBigDecimal("total_amount");
        transaction.tax = rs.getBigDecimal("tax");
        transaction.finalAmount = rs.getBigDecimal("final_amount");
        transaction.paymentMethod = rs.getString("payment_method");
        transaction.memberPhone = rs.getString("member_phone");
        transaction.operatorUsername = rs.getString("operator_username");
        transaction.operatorName = rs.getString("operator_name");
        transaction.status = rs.getString("status");
        transaction.items = new ArrayList<>();
        return transaction;
    }

    private static void addJoinedItem(Transaction transaction, ResultSet rs) throws SQLException {
        String productName = rs.getString("product_name");
        if (productName == null) {
            return;
        }
        Product product = new Product();
        product.id = rs.getInt("product_id");
        product.productCode = rs.getString("product_code");
        product.barcode = rs.getString("barcode");
        product.name = productName;
        product.price = rs.getBigDecimal("price");
        product.quantity = rs.getInt("quantity");
        product.category = rs.getString("category");
        transaction.items.add(product);
    }
}
