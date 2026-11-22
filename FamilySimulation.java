import javafx.application.Application;
import javafx.application.Platform;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.util.Callback;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

/**
 * Family 家庭配对模拟（JavaFX 版）。
 * 编译：javac --module-path "E:\study\javafx-sdk-17.0.9\lib" --add-modules javafx.controls -encoding UTF-8 FamilySimulation.java
 * 运行：java -Dprism.order=sw --module-path "E:\study\javafx-sdk-17.0.9\lib" --add-modules javafx.controls FamilySimulation
 * （-Dprism.order=sw 用软件渲染，可避开部分机器 NVIDIA 录屏/覆盖层导致的初始化失败；没有该问题时可省略）
 */
public class FamilySimulation extends Application {

    // ============================ 模型部分 ============================

    /** 三种家庭类型 */
    static final String[] TYPES = {"A>B", "A=B", "A<B"};
    /** 某种type占比达到该阈值即判定为胜利者 */
    static final double DOMINANCE_RATIO = 0.99;

    /** 配对方式 */
    enum PairingMode {
        RANDOM("随机配对（每个家庭随机选一个配偶）"),
        PAIR("随机一对一（打乱后两两配对）"),
        ALL("全组合配对（遍历所有组合并去重，种群膨胀较快）");

        final String label;
        PairingMode(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    /** 继承方式 */
    enum InheritMode {
        WEALTH("按上一代财富比例随机"),
        PARENT("随机继承父母一方"),
        RICHER("继承更富有一方（财富持平则随机）"),
        EQUAL("三种类型均等随机");

        final String label;
        InheritMode(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    /** 优惠方式：新家庭在家庭分配基础上额外获得的财富如何分配 */
    enum FavorMode {
        NONE("不优惠"),
        A("优惠A（额外财富全部给A）"),
        B("优惠B（额外财富全部给B）"),
        EQUAL("平等优惠（额外财富A/B平分）");

        final String label;
        FavorMode(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    /** 家庭：不可变模型 */
    static final class Family {
        final double totalMoney;
        final String type;
        final double aMoney;
        final double bMoney;

        Family(double totalMoney, String type) {
            this.totalMoney = totalMoney;
            this.type = (type != null) ? type : TYPES[RANDOM_LOCAL.get().nextInt(TYPES.length)];
            if ("A>B".equals(this.type)) {
                this.aMoney = totalMoney;
                this.bMoney = 0;
            } else if ("A=B".equals(this.type)) {
                this.aMoney = totalMoney / 2.0;
                this.bMoney = totalMoney / 2.0;
            } else { // A<B
                this.aMoney = 0;
                this.bMoney = totalMoney;
            }
        }

        /** 按显式 a/b 金额构造（用于优惠加成），totalMoney=aMoney+bMoney，类型保持继承结果 */
        private Family(double aMoney, double bMoney, String type) {
            this.totalMoney = aMoney + bMoney;
            this.type = type;
            this.aMoney = aMoney;
            this.bMoney = bMoney;
        }

        /** 按显式 a/b 金额创建家庭 */
        static Family explicit(double aMoney, double bMoney, String type) {
            return new Family(aMoney, bMoney, type);
        }

        /** 判断Family是否有效（totalMoney 需大于斩杀线） */
        boolean isValid(double threshold) {
            return totalMoney > threshold;
        }

        /**
         * 两个Family结合生成新的Family。
         * ignoreAllRules=true（感性配对）时忽略全部配对规则
         * （双方 totalMoney>斩杀线、f1.aMoney>f2.bMoney、后代 totalMoney>斩杀线）直接结合。
         */
        static Family marry(Family f1, Family f2, String newType, boolean ignoreAllRules,
                            double threshold) {
            double newTotalMoney = f1.aMoney + f2.bMoney;
            if (!ignoreAllRules) {
                if (!f1.isValid(threshold) || !f2.isValid(threshold)) return null;
                if (f1.aMoney <= f2.bMoney) return null;
                if (newTotalMoney <= threshold) return null;
            }
            return new Family(newTotalMoney, newType);
        }

        @Override
        public String toString() {
            return "Family(totalMoney=" + fmtMoney(totalMoney) + ", type='" + type + "', "
                    + "aMoney=" + fmtMoney(aMoney) + ", bMoney=" + fmtMoney(bMoney) + ")";
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Family)) return false;
            Family other = (Family) o;
            return this.type.equals(other.type) && this.totalMoney == other.totalMoney;
        }

        @Override
        public int hashCode() {
            return Objects.hash(type, totalMoney);
        }
    }

    /** 某一代的统计记录（工作线程构造，发布到 FX 线程后只读） */
    static final class GenerationRecord {
        final int gen;
        final List<Family> families;
        final int count;
        final int[] counts;      // 与 TYPES 顺序一致
        final double wealth;
        final double avg;
        String status;

        GenerationRecord(int gen, List<Family> families, String status) {
            this.gen = gen;
            this.families = families;
            this.count = families.size();
            this.counts = new int[TYPES.length];
            double total = 0;
            for (Family f : families) {
                for (int i = 0; i < TYPES.length; i++) {
                    if (TYPES[i].equals(f.type)) { this.counts[i]++; break; }
                }
                total += f.totalMoney;
            }
            this.wealth = total;
            this.avg = count == 0 ? 0 : total / count;
            this.status = status;
        }

        int getGen() { return gen; }
        int getCount() { return count; }
        int getCount(int i) { return counts[i]; }
        String getRatio(int i) { return count == 0 ? "-" : String.format(Locale.US, "%.2f%%", counts[i] * 100.0 / count); }
        String getWealthText() { return fmtMoney(wealth); }
        String getAvgText() { return String.format(Locale.US, "%.2f", avg); }
        String getStatus() { return status; }
        List<Family> getFamilies() { return families; }
    }

    /** 明细表行（带序号） */
    static final class DetailRow {
        final int idx;
        final Family family;
        DetailRow(int idx, Family family) { this.idx = idx; this.family = family; }
        int getIdx() { return idx; }
        String getType() { return family.type; }
        String getTotal() { return fmtMoney(family.totalMoney); }
        String getA() { return fmtMoney(family.aMoney); }
        String getB() { return fmtMoney(family.bMoney); }
    }

    // 每个工作线程独立的 Random，避免与其他线程共享
    static final ThreadLocal<Random> RANDOM_LOCAL = ThreadLocal.withInitial(Random::new);

    /** 金额展示：整数不带小数点，其余按紧凑格式输出 */
    static String fmtMoney(double value) {
        if (value == Math.rint(value) && !Double.isInfinite(value)) {
            return String.valueOf((long) value);
        }
        return String.format(Locale.US, "%g", value);
    }

    /**
     * 初始家庭：三种类型，每种类型生成 money 从 1 到 perType（各一个）的家庭，
     * 每种类型 perType 个，共 3*perType 个。
     */
    static List<Family> initialFamilies(int perType) {
        List<Family> families = new ArrayList<>(perType * TYPES.length);
        for (String type : TYPES) {
            for (int money = 1; money <= perType; money++) {
                families.add(new Family(money, type));
            }
        }
        Collections.shuffle(families);
        return families;
    }

    /** 按权重随机选择类型下标 */
    static int weightedIndex(double[] weights) {
        double total = 0;
        for (double w : weights) total += w;
        if (total <= 0) {
            return RANDOM_LOCAL.get().nextInt(TYPES.length);
        }
        double r = RANDOM_LOCAL.get().nextDouble() * total;
        for (int i = 0; i < weights.length; i++) {
            r -= weights[i];
            if (r < 0) return i;
        }
        return weights.length - 1;
    }

    /** 根据继承方式决定新家庭的type */
    static String sampleChildType(Family f1, Family f2, InheritMode mode, double[] wealthWeights) {
        Random rnd = RANDOM_LOCAL.get();
        switch (mode) {
            case WEALTH:
                return TYPES[weightedIndex(wealthWeights)];
            case PARENT:
                return rnd.nextBoolean() ? f1.type : f2.type;
            case RICHER:
                if (f1.totalMoney > f2.totalMoney) return f1.type;
                if (f2.totalMoney > f1.totalMoney) return f2.type;
                return rnd.nextBoolean() ? f1.type : f2.type;
            case EQUAL:
            default:
                return TYPES[rnd.nextInt(TYPES.length)];
        }
    }

    /**
     * 一对家庭产生一个后代（失败返回null）。
     * emotionality 为 0~100 的社会感性程度：以该概率忽略全部配对规则（双方/后代 totalMoney>斩杀线、
     * f1.aMoney>f2.bMoney）直接结合；后代在家庭分配基础上按 favorMode 获得 bonus 额外财富。
     */
    static Family produceChild(Family f1, Family f2, InheritMode inheritMode,
                               double[] wealthWeights, FavorMode favorMode,
                               double bonus, int emotionality, double threshold) {
        Random rnd = RANDOM_LOCAL.get();
        boolean emotional = emotionality > 0 && rnd.nextInt(100) < emotionality;
        String type = sampleChildType(f1, f2, inheritMode, wealthWeights);
        Family child = Family.marry(f1, f2, type, emotional, threshold);
        if (child == null) return null;
        if (favorMode == FavorMode.NONE || bonus <= 0) return child;

        double a = child.aMoney;
        double b = child.bMoney;
        switch (favorMode) {
            case A:
                a += bonus;
                break;
            case B:
                b += bonus;
                break;
            case EQUAL:
                a += bonus / 2.0;
                b += bonus / 2.0;
                break;
            default:
                return child;
        }
        return Family.explicit(a, b, type);
    }

    /**
     * 运行模拟。每产生一代调用 onGeneration；stop 被设置时尽快结束。
     * 返回全部代的记录。
     */
    static List<GenerationRecord> run(PairingMode pairingMode,
                                      InheritMode inheritMode,
                                      int maxGenerations,
                                      int perType,
                                      FavorMode favorMode,
                                      double bonus,
                                      int emotionality,
                                      double threshold,
                                      Consumer<GenerationRecord> onGeneration,
                                      AtomicBoolean stop) {
        Random rnd = RANDOM_LOCAL.get();
        List<Family> families = initialFamilies(perType);
        List<GenerationRecord> records = new ArrayList<>();

        // 第0代：初始家庭
        GenerationRecord initial = new GenerationRecord(0, families, "初始代");
        records.add(initial);
        if (onGeneration != null) onGeneration.accept(initial);

        for (int gen = 1; gen <= maxGenerations; gen++) {
            if (stop != null && stop.get()) break;

            // 上一代各type的财富总量，供财富比例继承使用
            double[] wealthWeights = new double[TYPES.length];
            for (Family f : families) {
                for (int i = 0; i < TYPES.length; i++) {
                    if (TYPES[i].equals(f.type)) { wealthWeights[i] += f.totalMoney; break; }
                }
            }

            Set<Family> seen = (pairingMode == PairingMode.ALL) ? new HashSet<>() : null;
            List<Family> children = new ArrayList<>();
            boolean stopped = false;

            if (pairingMode == PairingMode.ALL) {
                // 全组合：直接双重循环，周期性检查停止信号
                long pairIndex = 0;
                for (Family f1 : families) {
                    for (Family f2 : families) {
                        if ((pairIndex++ & 0xFFFFL) == 0 && stop != null && stop.get()) {
                            stopped = true;
                            break;
                        }
                        Family child = produceChild(f1, f2, inheritMode, wealthWeights,
                                favorMode, bonus, emotionality, threshold);
                        if (child != null && seen.add(child)) {
                            children.add(child);
                        }
                    }
                    if (stopped) break;
                }
            } else {
                List<Family> shuffled = new ArrayList<>(families);
                Collections.shuffle(shuffled, rnd);

                if (pairingMode == PairingMode.PAIR) {
                    // 打乱后相邻两个家庭组成一对；结合有方向性，方向随机决定
                    for (int i = 0; i + 1 < shuffled.size(); i += 2) {
                        Family a = shuffled.get(i);
                        Family b = shuffled.get(i + 1);
                        Family f1 = rnd.nextBoolean() ? a : b;
                        Family f2 = (f1 == a) ? b : a;
                        Family child = produceChild(f1, f2, inheritMode, wealthWeights,
                                favorMode, bonus, emotionality, threshold);
                        if (child != null) children.add(child);
                    }
                } else {
                    // RANDOM：每个家庭各自随机挑选一个配偶（配偶可被重复选中）
                    for (Family f1 : shuffled) {
                        Family f2;
                        if (shuffled.size() < 2) break;
                        do {
                            f2 = shuffled.get(rnd.nextInt(shuffled.size()));
                        } while (f2 == f1);
                        Family child = produceChild(f1, f2, inheritMode, wealthWeights,
                                favorMode, bonus, emotionality, threshold);
                        if (child != null) children.add(child);
                    }
                }
            }

            if (stopped) break;

            if (children.isEmpty()) {
                GenerationRecord rec = new GenerationRecord(gen, Collections.emptyList(), "无有效后代，模拟结束");
                records.add(rec);
                if (onGeneration != null) onGeneration.accept(rec);
                break;
            }

            // 判断是否有type占比达到阈值
            String winner = null;
            int n = children.size();
            for (int i = 0; i < TYPES.length; i++) {
                int c = 0;
                for (Family f : children) {
                    if (TYPES[i].equals(f.type)) c++;
                }
                if ((double) c / n >= DOMINANCE_RATIO) {
                    winner = TYPES[i];
                    break;
                }
            }

            String status;
            if (winner != null) {
                status = "\uD83C\uDFC6 胜利者：" + winner;
            } else if (gen == maxGenerations) {
                status = "达到最大代数，模拟结束";
            } else {
                status = "";
            }
            GenerationRecord rec = new GenerationRecord(gen, children, status);
            records.add(rec);
            if (onGeneration != null) onGeneration.accept(rec);

            families = children;
            if (winner != null) break;
        }

        return records;
    }

    // ============================ 界面部分 ============================

    private ComboBox<PairingMode> pairingBox;
    private ComboBox<InheritMode> inheritBox;
    private TextField maxGenField;
    private TextField countField;
    private ComboBox<FavorMode> favorBox;
    private TextField bonusField;
    private TextField thresholdField;
    private Slider emotionSlider;
    private Label emotionValue;
    private Button startBtn;
    private Button stopBtn;
    private Label statusLabel;
    private TableView<GenerationRecord> genTable;
    private TableView<DetailRow> detailTable;

    private volatile AtomicBoolean stopFlag;
    private Thread worker;

    @Override
    public void start(Stage stage) {
        stage.setTitle("Family 家庭配对模拟");

        BorderPane root = new BorderPane();

        // ---------- 顶部参数区 ----------
        VBox top = new VBox(8);
        top.setPadding(new Insets(10, 12, 6, 12));

        GridPane bar = new GridPane();
        bar.setHgap(8);
        bar.setVgap(8);

        pairingBox = new ComboBox<>(FXCollections.observableArrayList(PairingMode.values()));
        pairingBox.setValue(PairingMode.RANDOM);
        pairingBox.setPrefWidth(300);

        inheritBox = new ComboBox<>(FXCollections.observableArrayList(InheritMode.values()));
        inheritBox.setValue(InheritMode.WEALTH);
        inheritBox.setPrefWidth(260);

        maxGenField = new TextField("100");
        maxGenField.setPrefWidth(70);

        // 第二行：初始家庭数量 / 优惠方式 / 额外财富 / 社会感性程度
        countField = new TextField("100");
        countField.setPrefWidth(70);

        favorBox = new ComboBox<>(FXCollections.observableArrayList(FavorMode.values()));
        favorBox.setValue(FavorMode.NONE);
        favorBox.setPrefWidth(230);

        bonusField = new TextField("0");
        bonusField.setPrefWidth(70);

        // 第三行：斩杀线
        thresholdField = new TextField("32");
        thresholdField.setPrefWidth(70);

        emotionSlider = new Slider(0, 100, 0);
        emotionSlider.setShowTickMarks(true);
        emotionSlider.setMajorTickUnit(20);
        emotionSlider.setMinorTickCount(3);
        emotionSlider.setPrefWidth(170);
        emotionValue = new Label("0%");
        emotionSlider.valueProperty().addListener((obs, old, nv) ->
                emotionValue.setText(String.format(Locale.US, "%.0f%%", nv.doubleValue())));
        HBox emotionBox = new HBox(6, emotionSlider, emotionValue);
        HBox.setHgrow(emotionSlider, Priority.ALWAYS);

        startBtn = new Button("开始运行");
        stopBtn = new Button("停止");
        stopBtn.setDisable(true);
        startBtn.setOnAction(e -> startSimulation());
        stopBtn.setOnAction(e -> stopSimulation());

        bar.add(new Label("配对方式："), 0, 0);
        bar.add(pairingBox, 1, 0);
        bar.add(new Label("继承方式："), 2, 0);
        bar.add(inheritBox, 3, 0);
        bar.add(new Label("最大代数："), 4, 0);
        bar.add(maxGenField, 5, 0);
        bar.add(startBtn, 6, 0);
        bar.add(stopBtn, 7, 0);

        bar.add(new Label("每类家庭数："), 0, 1);
        bar.add(countField, 1, 1);
        bar.add(new Label("优惠方式："), 2, 1);
        bar.add(favorBox, 3, 1);
        bar.add(new Label("额外财富："), 4, 1);
        bar.add(bonusField, 5, 1);
        bar.add(new Label("社会感性程度："), 6, 1);
        bar.add(emotionBox, 7, 1);

        bar.add(new Label("斩杀线："), 0, 2);
        bar.add(thresholdField, 1, 2);

        for (int col : new int[]{1, 3, 7}) {
            ColumnConstraints cc = new ColumnConstraints();
            cc.setHgrow(Priority.ALWAYS);
            bar.getColumnConstraints().add(cc);
        }

        Label rule = new Label(
                "规则：初始代三种类型（A>B / A=B / A<B）每类 N 个家庭、money 为 1~N，N 由“每类家庭数”给定；"
                + "双方 totalMoney 大于“斩杀线”且 f1.aMoney>f2.bMoney 才能结合，"
                + "后代 totalMoney=f1.aMoney+f2.bMoney 且需大于“斩杀线”（默认 32，可自定义）；"
                + "“社会感性程度”是每对配对忽略全部配对条件、直接结合的概率（0~100%）；"
                + "“优惠”使每个新生家庭在家庭分配基础上额外获得财富（给A/给B/平分）；"
                + "某类型占比≥99% 即胜出。");
        rule.setWrapText(true);
        rule.setMaxWidth(Double.MAX_VALUE);
        rule.setStyle("-fx-text-fill: #666666;");

        statusLabel = new Label("就绪：选择配对方式与继承方式后点击“开始运行”");
        statusLabel.setStyle("-fx-text-fill: #0050b3;");

        top.getChildren().addAll(bar, rule, statusLabel);
        root.setTop(top);

        // ---------- 中间：上下两个表格 ----------
        VBox center = new VBox(8);
        center.setPadding(new Insets(0, 10, 10, 10));
        VBox.setVgrow(center, Priority.ALWAYS);

        VBox genBox = new VBox(4);
        Label genTitle = new Label("每一代结果（点击某行可查看该代家庭明细）");
        genTable = buildGenerationTable();
        VBox.setVgrow(genTable, Priority.ALWAYS);
        genBox.getChildren().addAll(genTitle, genTable);

        VBox detailBox = new VBox(4);
        Label detailTitle = new Label("该代家庭明细");
        detailTable = buildDetailTable();
        VBox.setVgrow(detailTable, Priority.ALWAYS);
        detailBox.getChildren().addAll(detailTitle, detailTable);

        VBox.setVgrow(genBox, Priority.ALWAYS);
        VBox.setVgrow(detailBox, Priority.ALWAYS);
        center.getChildren().addAll(genBox, detailBox);
        root.setCenter(center);
        BorderPane.setMargin(center, new Insets(0));

        Scene scene = new Scene(root, 1060, 720);
        stage.setScene(scene);
        stage.setMinWidth(1000);
        stage.setMinHeight(600);
        stage.show();
    }

    /** 上半部分：每一代统计表 */
    private TableView<GenerationRecord> buildGenerationTable() {
        TableView<GenerationRecord> table = new TableView<>();
        table.setColumnResizePolicy(TableView.UNCONSTRAINED_RESIZE_POLICY);

        addColumn(table, "代数", 60, GenerationRecord::getGen);
        addColumn(table, "家庭数", 70, GenerationRecord::getCount);
        addStrColumn(table, "A>B数量", 80, r -> String.valueOf(r.getCount(0)));
        addStrColumn(table, "A>B占比", 80, r -> r.getRatio(0));
        addStrColumn(table, "A=B数量", 80, r -> String.valueOf(r.getCount(1)));
        addStrColumn(table, "A=B占比", 80, r -> r.getRatio(1));
        addStrColumn(table, "A<B数量", 80, r -> String.valueOf(r.getCount(2)));
        addStrColumn(table, "A<B占比", 80, r -> r.getRatio(2));
        addStrColumn(table, "总财富", 100, GenerationRecord::getWealthText);
        addStrColumn(table, "平均财富", 90, GenerationRecord::getAvgText);
        TableColumn<GenerationRecord, String> statusCol =
                addStrColumn(table, "状态", 240, GenerationRecord::getStatus);
        statusCol.prefWidthProperty().bind(table.widthProperty().subtract(880));

        // 行底色：初始代灰色、胜出绿色、无后代红色
        table.setRowFactory(tv -> new TableRow<GenerationRecord>() {
            @Override
            protected void updateItem(GenerationRecord r, boolean empty) {
                super.updateItem(r, empty);
                if (empty || r == null) {
                    setStyle("");
                    return;
                }
                String bg = "";
                if (r.getGen() == 0) {
                    bg = "#f0f0f0";
                } else if (r.getStatus().startsWith("\uD83C\uDFC6")) {
                    bg = "#e6ffed";
                } else if (r.getStatus().contains("结束") && !r.getStatus().contains("最大代数")) {
                    bg = "#fff1f0";
                }
                setStyle(bg.isEmpty() ? "" : "-fx-background-color: " + bg + ";");
            }
        });

        // 点击某代 -> 刷新明细表
        table.getSelectionModel().selectedItemProperty().addListener((obs, old, rec) -> showDetail(rec));
        return table;
    }

    /** 下半部分：该代家庭明细表 */
    private TableView<DetailRow> buildDetailTable() {
        TableView<DetailRow> table = new TableView<>();
        table.setColumnResizePolicy(TableView.UNCONSTRAINED_RESIZE_POLICY);

        TableColumn<DetailRow, Number> idxCol = new TableColumn<>("序号");
        idxCol.setCellValueFactory(d -> new SimpleIntegerProperty(d.getValue().getIdx()));
        idxCol.setPrefWidth(90);
        TableColumn<DetailRow, String> typeCol = new TableColumn<>("类型");
        typeCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().getType()));
        typeCol.setPrefWidth(140);
        TableColumn<DetailRow, String> totalCol = new TableColumn<>("totalMoney");
        totalCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().getTotal()));
        totalCol.setPrefWidth(200);
        TableColumn<DetailRow, String> aCol = new TableColumn<>("aMoney");
        aCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().getA()));
        aCol.setPrefWidth(200);
        TableColumn<DetailRow, String> bCol = new TableColumn<>("bMoney");
        bCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().getB()));
        bCol.setPrefWidth(200);
        table.getColumns().addAll(List.of(idxCol, typeCol, totalCol, aCol, bCol));
        return table;
    }

    private TableColumn<GenerationRecord, Number> addColumn(
            TableView<GenerationRecord> table, String title, double width,
            ToIntFunction<GenerationRecord> valueFn) {
        TableColumn<GenerationRecord, Number> col = new TableColumn<>(title);
        col.setCellValueFactory(d -> new SimpleIntegerProperty(valueFn.applyAsInt(d.getValue())));
        col.setPrefWidth(width);
        col.setSortable(false);
        table.getColumns().add(col);
        return col;
    }

    private TableColumn<GenerationRecord, String> addStrColumn(
            TableView<GenerationRecord> table, String title, double width,
            Callback<GenerationRecord, String> valueFn) {
        TableColumn<GenerationRecord, String> col = new TableColumn<>(title);
        col.setCellValueFactory(d -> new SimpleStringProperty(valueFn.call(d.getValue())));
        col.setPrefWidth(width);
        col.setSortable(false);
        table.getColumns().add(col);
        return col;
    }

    private void showDetail(GenerationRecord rec) {
        detailTable.getItems().clear();
        if (rec == null) return;
        List<DetailRow> rows = new ArrayList<>(rec.getCount());
        int idx = 1;
        for (Family f : rec.getFamilies()) {
            rows.add(new DetailRow(idx++, f));
        }
        detailTable.getItems().addAll(rows);
    }

    // ---------- 运行控制 ----------

    private void startSimulation() {
        int maxGenerations;
        try {
            maxGenerations = Integer.parseInt(maxGenField.getText().trim());
            if (maxGenerations < 1) throw new NumberFormatException();
        } catch (NumberFormatException ex) {
            new Alert(Alert.AlertType.ERROR, "最大代数需要是正整数").showAndWait();
            return;
        }

        int perType;
        try {
            perType = Integer.parseInt(countField.getText().trim());
            if (perType < 1 || perType > 100000) throw new NumberFormatException();
        } catch (NumberFormatException ex) {
            new Alert(Alert.AlertType.ERROR, "每类家庭数需要是 1~100000 的整数").showAndWait();
            return;
        }

        double bonus;
        try {
            bonus = Double.parseDouble(bonusField.getText().trim());
            if (bonus < 0 || Double.isNaN(bonus) || Double.isInfinite(bonus)) {
                throw new NumberFormatException();
            }
        } catch (NumberFormatException ex) {
            new Alert(Alert.AlertType.ERROR, "额外财富需要是非负数字").showAndWait();
            return;
        }

        PairingMode pairing = pairingBox.getValue();
        InheritMode inherit = inheritBox.getValue();
        FavorMode favor = favorBox.getValue();
        int emotionality = (int) Math.round(emotionSlider.getValue());

        double threshold;
        try {
            threshold = Double.parseDouble(thresholdField.getText().trim());
            if (threshold < 0 || Double.isNaN(threshold) || Double.isInfinite(threshold)) {
                throw new NumberFormatException();
            }
        } catch (NumberFormatException ex) {
            new Alert(Alert.AlertType.ERROR, "斩杀线需要是非负数字").showAndWait();
            return;
        }

        genTable.getItems().clear();
        detailTable.getItems().clear();

        setRunning(true);
        statusLabel.setText("模拟运行中……");

        stopFlag = new AtomicBoolean(false);
        worker = new Thread(() -> {
            try {
                FamilySimulation.run(pairing, inherit, maxGenerations,
                        perType, favor, bonus, emotionality, threshold,
                        rec -> Platform.runLater(() -> appendGeneration(rec)),
                        stopFlag);
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    new Alert(Alert.AlertType.ERROR, "运行出错：" + ex).showAndWait();
                    statusLabel.setText("运行出错：" + ex.getMessage());
                });
            } finally {
                Platform.runLater(() -> {
                    setRunning(false);
                    int n = genTable.getItems().size();
                    if (stopFlag != null && stopFlag.get()) {
                        statusLabel.setText("已手动停止，当前共 " + n + " 代记录");
                    } else if (!statusLabel.getText().startsWith("运行出错")) {
                        statusLabel.setText("模拟结束，共 " + n + " 代记录");
                    }
                    if (n > 0) {
                        genTable.getSelectionModel().select(n - 1);
                        genTable.scrollTo(n - 1);
                    }
                });
            }
        }, "family-sim-worker");
        worker.setDaemon(true);
        worker.start();
    }

    private void stopSimulation() {
        if (stopFlag != null) {
            stopFlag.set(true);
            statusLabel.setText("正在停止……");
        }
    }

    private void setRunning(boolean running) {
        startBtn.setDisable(running);
        stopBtn.setDisable(!running);
        pairingBox.setDisable(running);
        inheritBox.setDisable(running);
        maxGenField.setDisable(running);
        countField.setDisable(running);
        favorBox.setDisable(running);
        bonusField.setDisable(running);
        thresholdField.setDisable(running);
        emotionSlider.setDisable(running);
    }

    private void appendGeneration(GenerationRecord rec) {
        genTable.getItems().add(rec);
        statusLabel.setText("已运行到第 " + rec.getGen() + " 代，当前家庭数：" + rec.getCount());
    }

    // ---------- 入口 ----------

    public static void main(String[] args) {
        launch(args);
    }
}
