package com.cashier.controller;

import com.cashier.i18n.I18nKeys;

import com.cashier.i18n.I18nManager;
import com.cashier.dao.DAOFactory;
import com.cashier.service.TransactionService;
import com.cashier.util.CurrencyUtil;
import com.cashier.util.DateTimeFormats;
import org.slf4j.Logger;
import com.cashier.util.LoggerFactoryUtil;
import javafx.fxml.FXML;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;

import java.sql.SQLException;
import javafx.scene.control.*;
import javafx.scene.chart.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

/**
 * 数据统计控制器
 * 处理销售统计和报表
 */
public class StatisticsController {
    private static final Logger logger = LoggerFactoryUtil.getLogger(StatisticsController.class);

    @FXML
    private DatePicker startDatePicker;

    @FXML
    private DatePicker endDatePicker;

    @FXML
    private ComboBox<String> timeRangeComboBox;

    @FXML
    private Label totalSalesLabel;

    @FXML
    private Label transactionCountLabel;

    @FXML
    private Label avgTransactionLabel;

    @FXML
    private Label memberSalesLabel;

    @FXML
    private Label cashSalesLabel;

    @FXML
    private Label wechatSalesLabel;

    @FXML
    private Label alipaySalesLabel;

    @FXML
    private Label cardSalesLabel;

    @FXML
    private Label topProductLabel;

    @FXML
    private Label topProductCountLabel;

    @FXML
    private Label topProductAmountLabel;

    @FXML
    private TableView<StatisticsRecord> categoryTable;

    @FXML
    private TableColumn<StatisticsRecord, String> categoryNameColumn;

    @FXML
    private TableColumn<StatisticsRecord, String> categoryCountColumn;

    @FXML
    private TableColumn<StatisticsRecord, String> categoryAmountColumn;

    @FXML
    private TableView<StatisticsRecord> hourlyTable;

    @FXML
    private TableColumn<StatisticsRecord, String> hourColumn;

    @FXML
    private TableColumn<StatisticsRecord, String> hourCountColumn;

    @FXML
    private TableColumn<StatisticsRecord, String> hourAmountColumn;

    @FXML
    private Button queryButton;

    @FXML
    private Button exportButton;

    @FXML
    private PieChart paymentMethodPieChart;

    @FXML
    private LineChart<String, Number> salesTrendLineChart;

    @FXML
    private BarChart<String, Number> categorySalesBarChart;

    /**
     * 统计页的一次取数结果（TD-029）：全部由后台线程在 SQL 里聚合好，FX 线程只做渲染。
     * 字段为 DAO 返回的行集合（不可变视图），跨线程传递安全。
     */
    private record StatisticsData(List<Map<String, Object>> methodRows,
                                  List<Map<String, Object>> productRows,
                                  List<Map<String, Object>> categoryRows,
                                  List<Map<String, Object>> hourlyRows,
                                  List<Map<String, Object>> dailyRows,
                                  Map<String, BigDecimal> returnsByMethod,
                                  Map<String, BigDecimal> returnsByDay) {
        static StatisticsData empty() {
            return new StatisticsData(List.of(), List.of(), List.of(), List.of(), List.of(),
                Map.of(), Map.of());
        }
    }

    /** 最近一次成功加载的有效交易笔数（净额口径），供导出守卫判断"有无数据"。 */
    private int lastEffectiveTransactionCount;

    /** 防止重复触发查询（后台线程仍在执行时忽略新查询） */
    private boolean statisticsQueryInProgress;

    /**
     * 初始化方法
     */
    @FXML
    private void initialize() {
        // 初始化时间范围下拉框
        timeRangeComboBox.setItems(javafx.collections.FXCollections.observableArrayList(
            "今天",
            "昨天",
            "本周",
            "上周",
            "本月",
            "上月",
            "自定义"
        ));
        com.cashier.util.I18nUiUtils.configureComboBox(
            timeRangeComboBox, com.cashier.util.I18nUiUtils::dateRange);
        timeRangeComboBox.getSelectionModel().select(0);

        // 设置默认日期范围（今天）
        LocalDate today = LocalDate.now();
        startDatePicker.setValue(today);
        endDatePicker.setValue(today);

        // 设置表格列
        setupCategoryTableColumns();
        setupHourlyTableColumns();

        // 执行查询
        handleQuery();

        // 监听时间范围变化
        timeRangeComboBox.setOnAction(event -> handleTimeRangeChange());
    }

    /**
     * 设置分类表格列
     */
    private void setupCategoryTableColumns() {
        categoryNameColumn.setCellValueFactory(cellData ->
            new javafx.beans.property.SimpleStringProperty(cellData.getValue().name));
        categoryCountColumn.setCellValueFactory(cellData ->
            new javafx.beans.property.SimpleStringProperty(String.valueOf(cellData.getValue().count)));
        categoryAmountColumn.setCellValueFactory(cellData ->
            new javafx.beans.property.SimpleStringProperty(CurrencyUtil.format(cellData.getValue().amount)));
    }

    /**
     * 设置小时表格列
     */
    private void setupHourlyTableColumns() {
        hourColumn.setCellValueFactory(cellData ->
            new javafx.beans.property.SimpleStringProperty(cellData.getValue().name));
        hourCountColumn.setCellValueFactory(cellData ->
            new javafx.beans.property.SimpleStringProperty(String.valueOf(cellData.getValue().count)));
        hourAmountColumn.setCellValueFactory(cellData ->
            new javafx.beans.property.SimpleStringProperty(CurrencyUtil.format(cellData.getValue().amount)));
    }

    /**
     * 处理时间范围变化
     */
    public void handleTimeRangeChange() {
        String selected = timeRangeComboBox.getSelectionModel().getSelectedItem();
        LocalDate today = LocalDate.now();

        switch (selected) {
            case "今天":
                startDatePicker.setValue(today);
                endDatePicker.setValue(today);
                break;
            case "昨天":
                LocalDate yesterday = today.minusDays(1);
                startDatePicker.setValue(yesterday);
                endDatePicker.setValue(yesterday);
                break;
            case "本周":
                LocalDate startOfWeek = today.minusDays(today.getDayOfWeek().getValue() - 1);
                startDatePicker.setValue(startOfWeek);
                endDatePicker.setValue(today);
                break;
            case "上周":
                LocalDate startOfLastWeek = today.minusDays(today.getDayOfWeek().getValue() - 1).minusWeeks(1);
                LocalDate endOfLastWeek = startOfLastWeek.plusDays(6);
                startDatePicker.setValue(startOfLastWeek);
                endDatePicker.setValue(endOfLastWeek);
                break;
            case "本月":
                LocalDate startOfMonth = today.withDayOfMonth(1);
                startDatePicker.setValue(startOfMonth);
                endDatePicker.setValue(today);
                break;
            case "上月":
                LocalDate startOfLastMonth = today.minusMonths(1).withDayOfMonth(1);
                LocalDate endOfLastMonth = today.withDayOfMonth(1).minusDays(1);
                startDatePicker.setValue(startOfLastMonth);
                endDatePicker.setValue(endOfLastMonth);
                break;
            case "自定义":
                // 不自动设置日期
                break;
            default:
                break;
        }
    }

    /**
     * 处理查询（DB 加载放到后台线程，聚合与 UI 更新经 runLater 回 FX，避免整段区间查询冻结界面）
     */
    @FXML
    public void handleQuery() {
        LocalDate startDate = startDatePicker.getValue();
        LocalDate endDate = endDatePicker.getValue();

        if (startDate == null || endDate == null) {
            showError(com.cashier.i18n.I18nManager.getInstance().get(I18nKeys.Runtime.SELECT_DATE_RANGE));
            return;
        }

        if (startDate.isAfter(endDate)) {
            showError(com.cashier.i18n.I18nManager.getInstance().get(I18nKeys.Runtime.INVALID_DATE_RANGE));
            return;
        }

        if (statisticsQueryInProgress) {
            return;
        }
        statisticsQueryInProgress = true;

        final String start = startDate.atStartOfDay().format(DateTimeFormats.STANDARD_DATE_TIME);
        final String end = endDate.plusDays(1).atStartOfDay().minusSeconds(1).format(DateTimeFormats.STANDARD_DATE_TIME);

        logger.info("StatisticsController: 后台加载统计数据开始...");
        Thread worker = new Thread(() -> {
            try {
                // TD-029：聚合全部下推到 SQL（SUM/GROUP BY），不再把区间内每笔交易连同明细
                // JOIN 成对象拉回来（用户可选任意区间，宽区间会把堆吃满）。
                // 返回行数 = 分组数（支付方式/商品/分类/小时/天），与区间内交易量无关。
                var transactionDAO = DAOFactory.getInstance().getTransactionDAO();
                // 区间内已完成的退货（净额口径，TD-003）：与查库同在后台线程，不能放 FX 线程
                var completedReturns = DAOFactory.getInstance().getReturnOrderDAO()
                    .findCompletedReturnsBetween(start, end);
                final StatisticsData data = new StatisticsData(
                    transactionDAO.revenueByMethodBetween(start, end),
                    transactionDAO.productSalesBetween(start, end),
                    transactionDAO.categorySalesBetween(start, end),
                    transactionDAO.hourlySalesBetween(start, end),
                    transactionDAO.summarizeDailyBetween(start, end),
                    TransactionService.returnsByMethod(completedReturns),
                    TransactionService.returnsByDay(completedReturns));
                javafx.application.Platform.runLater(() -> {
                    statisticsQueryInProgress = false;
                    renderStatistics(data);
                });
            } catch (SQLException e) {
                logger.error("加载统计数据失败", e);
                javafx.application.Platform.runLater(() -> {
                    statisticsQueryInProgress = false;
                    showError(com.cashier.i18n.I18nManager.getInstance().get(I18nKeys.Error.LOAD_DATA) + ": " + e.getMessage());
                    renderStatistics(StatisticsData.empty());
                });
            }
        }, "statistics-query");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * 处理刷新
     */
    @FXML
    public void handleRefresh() {
        // 重新查询
        handleQuery();
        
        logger.info("数据统计已刷新");
    }

    /** 取某渠道（归一化代码）在区间内已完成的退货金额（元）。 */
    private static double channelReturns(Map<String, BigDecimal> returnsByMethod, String channel) {
        BigDecimal amount = returnsByMethod == null ? null : returnsByMethod.get(channel);
        return amount == null ? 0.0 : amount.doubleValue();
    }

    /**
     * 渲染统计数据（FX 线程，只读后台已经聚合好的 {@link StatisticsData}）。
     *
     * <p>营业额为净额口径（TD-003）：已整单退款（{@code status='REFUNDED'}）的交易在 SQL 聚合时
     * 就已剔除（销售额/渠道桶/商品/分类/时段/趋势一并剔除），再按退款方式扣掉该区间已完成的退货金额。
     * 趋势折线同样对齐净额口径：日聚合 − 按退货完成日冲减，与月报 {@code dailyAmounts} 一致。</p>
     *
     * @param data 后台线程聚合好的取数结果
     */
    private void renderStatistics(StatisticsData data) {
        // 总销售额 / 笔数 / 会员销售额：来自按支付方式聚合的行（排除 REFUNDED 后的净销售）
        double totalSales = 0.0;
        int transactionCount = 0;
        double memberSales = 0.0;

        // 按支付方式统计（DAO 已归一化合并，code 是 CASH/WECHAT/ALIPAY/CARD/... 代码）
        double cashSales = 0.0;
        double wechatSales = 0.0;
        double alipaySales = 0.0;
        double cardSales = 0.0;

        for (Map<String, Object> row : data.methodRows()) {
            transactionCount += ((Number) row.get("count")).intValue();
            double amount = ((BigDecimal) row.get("amount")).doubleValue();
            memberSales += ((BigDecimal) row.get("memberAmount")).doubleValue();
            totalSales += amount;
            switch (String.valueOf(row.get("code"))) {
                case "CASH" -> cashSales += amount;
                case "WECHAT" -> wechatSales += amount;
                case "ALIPAY" -> alipaySales += amount;
                case "CARD" -> cardSales += amount;
                default -> logger.debug("跳过未知支付方式统计: {}", row.get("code"));
            }
        }

        // 商品统计：SQL 已按 quantity 倒序，第一名即热销商品
        Map<String, Integer> productCountMap = new LinkedHashMap<>();
        Map<String, Double> productAmountMap = new LinkedHashMap<>();
        for (Map<String, Object> row : data.productRows()) {
            String name = (String) row.get("name");
            productCountMap.put(name, ((Number) row.get("quantity")).intValue());
            productAmountMap.put(name, ((BigDecimal) row.get("amount")).doubleValue());
        }

        // 分类统计（明细没有商品 ID 或商品已删时 DAO 返回 NULL 分类；空串同样按未分类展示）
        Map<String, Integer> categoryCountMap = new HashMap<>();
        Map<String, Double> categoryAmountMap = new HashMap<>();
        String uncategorized = I18nManager.getInstance().get(I18nKeys.Report.UNCATEGORIZED);
        for (Map<String, Object> row : data.categoryRows()) {
            String category = (String) row.get("category");
            if (category == null || category.isEmpty()) {
                category = uncategorized;
            }
            categoryCountMap.put(category, ((Number) row.get("quantity")).intValue());
            categoryAmountMap.put(category, ((BigDecimal) row.get("amount")).doubleValue());
        }

        // 小时统计（键形如 "yyyy-MM-dd HH"，截末两位转小时；脏数据按解析失败跳过）
        Map<Integer, Integer> hourCountMap = new TreeMap<>();
        Map<Integer, Double> hourAmountMap = new TreeMap<>();
        for (Map<String, Object> row : data.hourlyRows()) {
            String hourKey = (String) row.get("hourKey");
            if (hourKey == null || hourKey.length() < 13) {
                continue;
            }
            try {
                int hour = Integer.parseInt(hourKey.substring(11));
                // 跨天查询时同一小时有多行（不同日期的 hourKey 不同），必须累加
                hourCountMap.merge(hour, ((Number) row.get("count")).intValue(), Integer::sum);
                hourAmountMap.merge(hour, ((BigDecimal) row.get("amount")).doubleValue(), Double::sum);
            } catch (NumberFormatException e) {
                // 时间戳格式损坏，跳过（与原内存聚合的 parse-fail-skip 等价）
            }
        }

        // 营业额净额口径（TD-003）：扣掉区间内已完成的退货，并按退款方式冲减对应渠道桶。
        // 现金退款减少现金桶、退回余额只影响总额——与日报/交班同一口径。
        Map<String, BigDecimal> returnsByMethod = data.returnsByMethod();
        BigDecimal refundedAmount = TransactionService.totalReturns(returnsByMethod);
        totalSales -= refundedAmount.doubleValue();
        cashSales -= channelReturns(returnsByMethod, "CASH");
        wechatSales -= channelReturns(returnsByMethod, "WECHAT");
        alipaySales -= channelReturns(returnsByMethod, "ALIPAY");
        cardSales -= channelReturns(returnsByMethod, "CARD");

        lastEffectiveTransactionCount = transactionCount;

        // 更新UI
        totalSalesLabel.setText(CurrencyUtil.format(totalSales));
        transactionCountLabel.setText(String.valueOf(transactionCount));
        avgTransactionLabel.setText(transactionCount > 0 ? CurrencyUtil.format(totalSales / transactionCount) : CurrencyUtil.format(0));
        memberSalesLabel.setText(CurrencyUtil.format(memberSales));
        cashSalesLabel.setText(CurrencyUtil.format(cashSales));
        wechatSalesLabel.setText(CurrencyUtil.format(wechatSales));
        alipaySalesLabel.setText(CurrencyUtil.format(alipaySales));
        cardSalesLabel.setText(CurrencyUtil.format(cardSales));

        // 找出销售最多的商品
        if (!productCountMap.isEmpty()) {
            Map.Entry<String, Integer> top = productCountMap.entrySet().iterator().next();
            topProductLabel.setText(top.getKey());
            topProductCountLabel.setText(String.valueOf(top.getValue()));
            topProductAmountLabel.setText(CurrencyUtil.format(productAmountMap.get(top.getKey())));
        } else {
            topProductLabel.setText(com.cashier.i18n.I18nManager.getInstance().get(I18nKeys.Statistics.NO_DATA));
            topProductCountLabel.setText(com.cashier.i18n.I18nManager.getInstance().get(I18nKeys.MemberEdit.POINTS_HINT));
            topProductAmountLabel.setText(CurrencyUtil.format(0));
        }

        // 更新分类表格
        updateCategoryTable(categoryCountMap, categoryAmountMap);

        // 更新小时表格
        updateHourlyTable(hourCountMap, hourAmountMap);

        // 更新图表（趋势 = 日聚合 − 按退货完成日冲减，与月报 dailyAmounts 同口径）
        Map<String, BigDecimal> dailyNet = new TreeMap<>();
        for (Map<String, Object> row : data.dailyRows()) {
            dailyNet.merge((String) row.get("day"), (BigDecimal) row.get("amount"), BigDecimal::add);
        }
        for (Map.Entry<String, BigDecimal> entry : data.returnsByDay().entrySet()) {
            dailyNet.merge(entry.getKey(), entry.getValue().negate(), BigDecimal::add);
        }
        updateCharts(cashSales, wechatSales, alipaySales, cardSales, dailyNet,
            categoryCountMap, categoryAmountMap);
    }

    /**
     * 更新分类表格
     */
    private void updateCategoryTable(Map<String, Integer> countMap, Map<String, Double> amountMap) {
        javafx.collections.ObservableList<StatisticsRecord> list = javafx.collections.FXCollections.observableArrayList();

        for (String category : countMap.keySet()) {
            list.add(new StatisticsRecord(category, countMap.get(category), amountMap.get(category)));
        }

        // 按金额排序
        list.sort((a, b) -> Double.compare(b.amount, a.amount));
        categoryTable.setItems(list);
    }

    /**
     * 更新小时表格
     */
    private void updateHourlyTable(Map<Integer, Integer> countMap, Map<Integer, Double> amountMap) {
        javafx.collections.ObservableList<StatisticsRecord> list = javafx.collections.FXCollections.observableArrayList();

        for (int hour = 0; hour < 24; hour++) {
            if (countMap.containsKey(hour)) {
                list.add(new StatisticsRecord(
                    String.format("%02d:00-%02d:00", hour, hour + 1),
                    countMap.get(hour),
                    amountMap.get(hour)
                ));
            }
        }

        hourlyTable.setItems(list);
    }

    /**
     * 处理导出
     */
    @FXML
    public void handleExport() {
        // TD-029 后明细列表不再落地内存，按聚合出的有效笔数判断有无数据。
        // 行为变化：区间内全是已退款交易时，此前（明细非空）可导出空口径报表，现在提示无数据。
        if (lastEffectiveTransactionCount <= 0) {
            showError(com.cashier.i18n.I18nManager.getInstance().get("runtime.no_export_statistics"));
            return;
        }

        // 显示导出格式选择对话框
        ChoiceDialog<String> formatDialog = new ChoiceDialog<>(
            "Excel", "Excel", "PDF"
        );
        formatDialog.setTitle(com.cashier.i18n.I18nManager.getInstance().get(I18nKeys.Label.EXPORT_FORMAT));
        formatDialog.setHeaderText(com.cashier.i18n.I18nManager.getInstance().get(I18nKeys.Label.PLEASE_SELECT_FORMAT));
        formatDialog.setContentText(com.cashier.i18n.I18nManager.getInstance().get(I18nKeys.Runtime.FORMAT_LABEL));

        formatDialog.showAndWait().ifPresent(format -> {
            com.cashier.util.ExportUtil.ExportFormat exportFormat =
                "Excel".equals(format) ? com.cashier.util.ExportUtil.ExportFormat.EXCEL
                                      : com.cashier.util.ExportUtil.ExportFormat.PDF;

            exportStatistics(exportFormat);
        });
    }

    /**
     * 导出统计数据
     */
    private void exportStatistics(com.cashier.util.ExportUtil.ExportFormat format) {
        try {
            // 准备表头
            java.util.List<String> headers = java.util.Arrays.asList(
                "统计项目", "数值"
            );

            // 准备数据
            java.util.List<String[]> data = new java.util.ArrayList<>();

            // 添加汇总统计数据
            data.add(new String[]{"总体销售额", totalSalesLabel.getText()});
            data.add(new String[]{"交易数量", transactionCountLabel.getText()});
            data.add(new String[]{"平均客单价", avgTransactionLabel.getText()});
            data.add(new String[]{"会员销售额", memberSalesLabel.getText()});
            data.add(new String[]{"现金销售额", cashSalesLabel.getText()});
            data.add(new String[]{"微信销售额", wechatSalesLabel.getText()});
            data.add(new String[]{"支付宝销售额", alipaySalesLabel.getText()});
            data.add(new String[]{"银行卡销售额", cardSalesLabel.getText()});
            data.add(new String[]{"", ""}); // 空行分隔

            // 添加商品排名
            data.add(new String[]{"热销商品", topProductLabel.getText()});
            data.add(new String[]{"热销商品销量", topProductCountLabel.getText()});
            data.add(new String[]{"热销商品销售额", topProductAmountLabel.getText()});
            data.add(new String[]{"", ""}); // 空行分隔

            // 添加分类统计
            data.add(new String[]{"分类销售统计", ""});
            for (StatisticsRecord record : categoryTable.getItems()) {
                data.add(new String[]{
                    "  " + record.name,
                    String.format(java.util.Locale.ROOT, "%d 笔, ¥%.2f", record.count, record.amount)
                });
            }
            data.add(new String[]{"", ""}); // 空行分隔

            // 添加时段统计
            data.add(new String[]{"时段销售统计", ""});
            for (StatisticsRecord record : hourlyTable.getItems()) {
                data.add(new String[]{
                    "  " + record.name,
                    String.format(java.util.Locale.ROOT, "%d 笔, ¥%.2f", record.count, record.amount)
                });
            }

            // 导出数据
            String timeRange = startDatePicker.getValue() + " 至 " + endDatePicker.getValue();
            String filePath = com.cashier.util.ExportUtil.export(
                "数据统计报表 (" + timeRange + ")",
                headers,
                data,
                format,
                "数据统计"
            );

            if (filePath != null) {
                com.cashier.util.StatusBarManager.updateSuccess(
                    com.cashier.i18n.I18nManager.getInstance().get(I18nKeys.Success.EXPORT));
                Alert successAlert = new Alert(Alert.AlertType.INFORMATION);
                successAlert.setTitle(com.cashier.i18n.I18nManager.getInstance().get(I18nKeys.Success.EXPORT));
                successAlert.setHeaderText(null);
                successAlert.setContentText(com.cashier.i18n.I18nManager.getInstance().get(I18nKeys.Runtime.EXPORT_SUCCESS_PATH) + "\n" + filePath);
                successAlert.showAndWait();
                logger.info("统计数据导出成功: {}", filePath);
            } else {
                showError(com.cashier.i18n.I18nManager.getInstance().get(I18nKeys.Error.EXPORT_FAILED));
            }
        } catch (Exception e) {
            logger.error("导出统计数据失败", e);
            showError(com.cashier.i18n.I18nManager.getInstance().get(I18nKeys.Runtime.EXPORT_FAILED_DETAIL, e.getMessage()));
        }
    }

    /**
     * 显示错误信息
     * @param message 错误消息
     */
    private void showError(String message) {
        com.cashier.util.FXUtils.showError(message);
    }

    /**
     * 更新图表
     */
    private void updateCharts(double cashSales, double wechatSales, double alipaySales, double cardSales,
                             Map<String, BigDecimal> dailyNet, Map<String, Integer> categoryCountMap,
                             Map<String, Double> categoryAmountMap) {
        // 更新支付方式分布饼图
        updatePaymentMethodPieChart(cashSales, wechatSales, alipaySales, cardSales);

        // 更新销售趋势折线图
        updateSalesTrendLineChart(dailyNet);

        // 更新分类销售柱状图
        updateCategorySalesBarChart(categoryCountMap, categoryAmountMap);
    }

    /**
     * 更新支付方式分布饼图
     */
    private void updatePaymentMethodPieChart(double cashSales, double wechatSales, double alipaySales, double cardSales) {
        ObservableList<PieChart.Data> pieChartData = FXCollections.observableArrayList();
        
        if (cashSales > 0) {
            pieChartData.add(new PieChart.Data(I18nManager.getInstance().get(I18nKeys.Runtime.PAYMENT_CASH), cashSales));
        }
        if (wechatSales > 0) {
            pieChartData.add(new PieChart.Data(I18nManager.getInstance().get(I18nKeys.Runtime.PAYMENT_WECHAT), wechatSales));
        }
        if (alipaySales > 0) {
            pieChartData.add(new PieChart.Data(I18nManager.getInstance().get(I18nKeys.Runtime.PAYMENT_ALIPAY), alipaySales));
        }
        if (cardSales > 0) {
            pieChartData.add(new PieChart.Data(I18nManager.getInstance().get(I18nKeys.Runtime.PAYMENT_CARD), cardSales));
        }
        
        paymentMethodPieChart.setData(pieChartData);
        paymentMethodPieChart.setTitle(com.cashier.i18n.I18nManager.getInstance().get("statistics.payment_distribution"));
        paymentMethodPieChart.setLegendSide(javafx.geometry.Side.RIGHT);
        
        // 为每个数据项添加百分比显示
        for (PieChart.Data data : pieChartData) {
            double total = cashSales + wechatSales + alipaySales + cardSales;
            double percentage = (data.getPieValue() / total) * 100;
            data.setName(String.format(java.util.Locale.ROOT, "%s (%.1f%%)", data.getName(), percentage));
        }
    }

    /**
     * 更新销售趋势折线图
     */
    private void updateSalesTrendLineChart(Map<String, BigDecimal> dailyNet) {
        // 创建数据系列（键已是 yyyy-MM-dd 日聚合，净额口径：日销售 − 当日完成的退货）
        XYChart.Series<String, Number> series = new XYChart.Series<>();
        series.setName(I18nManager.getInstance().get(I18nKeys.Chart.SERIES_SALES));

        for (Map.Entry<String, BigDecimal> entry : dailyNet.entrySet()) {
            series.getData().add(new XYChart.Data<>(entry.getKey(), entry.getValue().doubleValue()));
        }
        
        salesTrendLineChart.getData().clear();
        salesTrendLineChart.getData().add(series);
        salesTrendLineChart.setTitle(com.cashier.i18n.I18nManager.getInstance().get("statistics.sales_trend"));
        salesTrendLineChart.getXAxis().setLabel(I18nManager.getInstance().get(I18nKeys.Chart.DATE));
        salesTrendLineChart.getYAxis().setLabel(I18nManager.getInstance().get(I18nKeys.Chart.SERIES_SALES));
        salesTrendLineChart.setCreateSymbols(true);
        salesTrendLineChart.setLegendVisible(true);
    }

    /**
     * 更新分类销售柱状图
     */
    private void updateCategorySalesBarChart(Map<String, Integer> categoryCountMap, Map<String, Double> categoryAmountMap) {
        // 创建数据系列
        XYChart.Series<String, Number> series = new XYChart.Series<>();
        series.setName(I18nManager.getInstance().get(I18nKeys.Chart.SERIES_SALES));
        
        // 按销售额排序
        List<Map.Entry<String, Double>> sortedCategories = new ArrayList<>(categoryAmountMap.entrySet());
        sortedCategories.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));
        
        // 限制显示前10个分类
        int maxCategories = Math.min(sortedCategories.size(), 10);
        for (int i = 0; i < maxCategories; i++) {
            Map.Entry<String, Double> entry = sortedCategories.get(i);
            series.getData().add(new XYChart.Data<>(entry.getKey(), entry.getValue()));
        }
        
        categorySalesBarChart.getData().clear();
        categorySalesBarChart.getData().add(series);
        categorySalesBarChart.setTitle(com.cashier.i18n.I18nManager.getInstance().get("runtime.chart.category_sales"));
        categorySalesBarChart.getXAxis().setLabel(I18nManager.getInstance().get(I18nKeys.Chart.CATEGORY));
        categorySalesBarChart.getYAxis().setLabel(I18nManager.getInstance().get(I18nKeys.Chart.SERIES_SALES));
        categorySalesBarChart.setLegendVisible(true);
    }

    /**
     * 统计记录内部类
     */
    private static class StatisticsRecord {
        String name;
        int count;
        double amount;

        public StatisticsRecord(String name, int count, double amount) {
            this.name = name;
            this.count = count;
            this.amount = amount;
        }
    }
}
