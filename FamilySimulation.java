import javafx.application.Application;
import javafx.application.Platform;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.control.SplitPane;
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
    /** 批量运行次数 */
    static final int BATCH_RUNS = 100;

    /** 配对方式 */
    enum PairingMode {
        RANDOM("随机配对（每个家庭随机选一个配偶）"),
        PAIR("随机一对一（打乱后两两配对）"),
        ALL("全组合配对（遍历所有组合并去重，种群膨胀较快）");

        final String label;
        PairingMode(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    /** 继承方式：决定新生家庭的 type 如何从上一代/父母继承（枚举顺序即下拉框顺序） */
    enum InheritMode {
        FATHER("继承父亲（A）"),
        MOTHER("继承母亲（B）"),
        PARENT("随机继承父亲或母亲"),
        WEALTH("按上一代财富比例随机"),
        EQUAL("完全随机"),
        BIAS_GT("偏心 A>B（50%/25%/25%）"),
        BIAS_EQ("偏心 A=B（50%/25%/25%）"),
        BIAS_LT("偏心 A<B（50%/25%/25%）");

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

    /** 结合条件的计算方式：A 方需要压过 B 方的程度 */
    enum GapMode {
        ADD("加数（A > B + n）"),
        MULTIPLY("倍数（A > n × B）");

        final String label;
        GapMode(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    /** 家庭：不可变模型 */
    static final class Family {
        final double totalMoney;
        final String type;
        final double aMoney;
        final double bMoney;

        /** 该家庭没有 A 方（不能充当父亲 f1） */
        final boolean aNull;
        /** 该家庭没有 B 方（不能充当母亲 f2） */
        final boolean bNull;

        Family(double totalMoney, String type) {
            this(totalMoney, type, false, false);
        }

        Family(double totalMoney, String type, boolean aNull, boolean bNull) {
            this.totalMoney = totalMoney;
            this.type = (type != null) ? type : TYPES[RANDOM_LOCAL.get().nextInt(TYPES.length)];
            this.aNull = aNull;
            this.bNull = bNull;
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
            this.aNull = false;
            this.bNull = false;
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
         * （双方 totalMoney>斩杀线、A>B 条件、后代 totalMoney>斩杀线）直接结合。
         * gapMode=ADD 时要求 f1.aMoney > f2.bMoney + gap；MULTIPLY 时要求 f1.aMoney > gap * f2.bMoney。
         */
        static Family marry(Family f1, Family f2, String newType, boolean ignoreAllRules,
                            double threshold, double gap, GapMode gapMode) {
            double newTotalMoney = f1.aMoney + f2.bMoney;
            if (!ignoreAllRules) {
                if (f1.aNull || f2.bNull) return null;   // 缺 A 方的不能当父亲，缺 B 方的不能当母亲
                if (!f1.isValid(threshold) || !f2.isValid(threshold)) return null;
                double required = (gapMode == GapMode.MULTIPLY) ? f2.bMoney * gap : f2.bMoney + gap;
                if (f1.aMoney <= required) return null;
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

    /** 批量运行的统计结果（一次运行一行） */
    static final class BatchResult {
        final int index;
        final int[] vanishGen;   // 与 TYPES 顺序一致，-1 表示该类型从未消失
        final String winner;     // null 表示没有类型达到胜出条件
        final int finalCount;
        final int totalGen;      // 总运行批次（最后一代的代数）

        private BatchResult(int index, int[] vanishGen, String winner, int finalCount, int totalGen) {
            this.index = index;
            this.vanishGen = vanishGen;
            this.winner = winner;
            this.finalCount = finalCount;
            this.totalGen = totalGen;
        }

        /** 汇总一次完整运行的各代记录 */
        static BatchResult of(int index, List<GenerationRecord> records) {
            int[] vanish = {-1, -1, -1};
            String winner = null;
            for (GenerationRecord r : records) {
                for (int i = 0; i < TYPES.length; i++) {
                    if (vanish[i] < 0 && r.counts[i] == 0) vanish[i] = r.gen;
                }
                if (r.count == 0) continue;   // 空代（无有效后代）不参与胜者判定
                for (int i = 0; i < TYPES.length; i++) {
                    if (winner == null && (double) r.counts[i] / r.count >= DOMINANCE_RATIO) {
                        winner = TYPES[i];
                    }
                }
            }
            int finalCount = records.isEmpty() ? 0 : records.get(records.size() - 1).count;
            int totalGen = records.isEmpty() ? 0 : records.get(records.size() - 1).gen;
            return new BatchResult(index, vanish, winner, finalCount, totalGen);
        }

        String getIndexText() { return String.valueOf(index); }

        String getVanishText(int i) {
            if (vanishGen[i] < 0) return "—";
            String text = String.valueOf(vanishGen[i]);
            return vanishGen[i] == totalGen ? text + "（最后批次）" : text;
        }

        String getWinnerText() { return winner == null ? "无胜者" : winner; }

        String getFinalCountText() { return String.valueOf(finalCount); }

        String getTotalGenText() { return String.valueOf(totalGen); }
    }

    /** 一次运行所需的参数（校验后的快照） */
    static final class SimParams {
        final PairingMode pairing;
        final InheritMode inherit;
        final int maxGenerations;
        final int perType;
        final FavorMode favor;
        final double bonusMin;
        final double bonusMax;
        final int emotionality;
        final double threshold;
        final double gap;
        final GapMode gapMode;
        final int batchRuns;

        SimParams(PairingMode pairing, InheritMode inherit, int maxGenerations, int perType,
                  FavorMode favor, double bonusMin, double bonusMax, int emotionality,
                  double threshold, double gap, GapMode gapMode, int batchRuns) {
            this.pairing = pairing;
            this.inherit = inherit;
            this.maxGenerations = maxGenerations;
            this.perType = perType;
            this.favor = favor;
            this.bonusMin = bonusMin;
            this.bonusMax = bonusMax;
            this.emotionality = emotionality;
            this.threshold = threshold;
            this.gap = gap;
            this.gapMode = gapMode;
            this.batchRuns = batchRuns;
        }
    }

    /** 明细表行（带序号） */
    static final class DetailRow {
        final int idx;
        final Family family;
        DetailRow(int idx, Family family) { this.idx = idx; this.family = family; }
        int getIdx() { return idx; }
        String getType() { return family.type; }
        String getTotal() { return fmtMoney(family.totalMoney); }
        String getA() { return family.aNull ? "null" : fmtMoney(family.aMoney); }
        String getB() { return family.bNull ? "null" : fmtMoney(family.bMoney); }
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
     * 其中 A>B 类型有一半家庭 B 方缺失（bNull），A<B 类型有一半家庭 A 方缺失（aNull）。
     */
    static List<Family> initialFamilies(int perType) {
        List<Family> families = new ArrayList<>(perType * TYPES.length);
        for (String type : TYPES) {
            for (int money = 1; money <= perType; money++) {
                boolean aNull = "A<B".equals(type) && (money % 2 == 0);
                boolean bNull = "A>B".equals(type) && (money % 2 == 0);
                families.add(new Family(money, type, aNull, bNull));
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

    /**
     * 根据继承方式决定新家庭的type。
     * f1 为父亲（A方，提供 aMoney），f2 为母亲（B方，提供 bMoney）。
     */
    static String sampleChildType(Family f1, Family f2, InheritMode mode, double[] wealthWeights) {
        Random rnd = RANDOM_LOCAL.get();
        switch (mode) {
            case WEALTH:
                return TYPES[weightedIndex(wealthWeights)];
            case FATHER:
                return f1.type;
            case MOTHER:
                return f2.type;
            case PARENT:
                return rnd.nextBoolean() ? f1.type : f2.type;
            case BIAS_GT:
                return biasedType(0);
            case BIAS_EQ:
                return biasedType(1);
            case BIAS_LT:
                return biasedType(2);
            case EQUAL:
            default:
                return TYPES[rnd.nextInt(TYPES.length)];
        }
    }

    /** 按 50% / 25% / 25% 加权随机：favoredIdx 指向的类型占 50%，其余各 25% */
    static String biasedType(int favoredIdx) {
        double[] weights = new double[TYPES.length];
        for (int i = 0; i < weights.length; i++) {
            weights[i] = (i == favoredIdx) ? 50 : 25;
        }
        return TYPES[weightedIndex(weights)];
    }

    /**
     * 一对家庭产生一个后代（失败返回null）。
     * emotionality 为 0~100 的社会感性程度：以该概率忽略全部配对规则直接结合；
     * 后代在家庭分配基础上按 favorMode 获得 [bonusMin, bonusMax] 范围内的随机额外财富。
     */
    static Family produceChild(Family f1, Family f2, InheritMode inheritMode,
                               double[] wealthWeights, FavorMode favorMode,
                               double bonusMin, double bonusMax, int emotionality,
                               double threshold, double gap, GapMode gapMode) {
        Random rnd = RANDOM_LOCAL.get();
        boolean emotional = emotionality > 0 && rnd.nextInt(100) < emotionality;
        String type = sampleChildType(f1, f2, inheritMode, wealthWeights);
        Family child = Family.marry(f1, f2, type, emotional, threshold, gap, gapMode);
        if (child == null) return null;

        double bonus = (bonusMax <= 0) ? 0 : bonusMin + rnd.nextDouble() * (bonusMax - bonusMin);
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
                                      double bonusMin,
                                      double bonusMax,
                                      int emotionality,
                                      double threshold,
                                      double gap,
                                      GapMode gapMode,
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
                                favorMode, bonusMin, bonusMax, emotionality, threshold, gap, gapMode);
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
                                favorMode, bonusMin, bonusMax, emotionality, threshold, gap, gapMode);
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
                                favorMode, bonusMin, bonusMax, emotionality, threshold, gap, gapMode);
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
        }

        return records;
    }

    // ============================ 界面部分 ============================

    private ComboBox<PairingMode> pairingBox;
    private ComboBox<InheritMode> inheritBox;
    private TextField maxGenField;
    private TextField countField;
    private ComboBox<FavorMode> favorBox;
    private TextField bonusMinField;
    private TextField bonusMaxField;
    private TextField thresholdField;
    private TextField gapField;
    private ComboBox<GapMode> gapModeBox;
    private TextField batchRunsField;
    private Slider emotionSlider;
    private Label emotionValue;
    private Button startBtn;
    private Button stopBtn;
    private Button batchBtn;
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

        // 第二行：初始家庭数量 / 优惠方式 / 额外财富（随机区间）/ 社会感性程度
        countField = new TextField("100");
        countField.setPrefWidth(70);

        favorBox = new ComboBox<>(FXCollections.observableArrayList(FavorMode.values()));
        favorBox.setValue(FavorMode.NONE);
        favorBox.setPrefWidth(230);

        bonusMinField = new TextField("0");
        bonusMinField.setPrefWidth(60);
        bonusMaxField = new TextField("0");
        bonusMaxField.setPrefWidth(60);
        HBox bonusBox = new HBox(4, bonusMinField, new Label("~"), bonusMaxField);

        // 第三行：斩杀线 + 结合条件（加数/倍数）
        thresholdField = new TextField("32");
        thresholdField.setPrefWidth(70);

        gapField = new TextField("0");
        gapField.setPrefWidth(60);

        gapModeBox = new ComboBox<>(FXCollections.observableArrayList(GapMode.values()));
        gapModeBox.setValue(GapMode.ADD);
        gapModeBox.setPrefWidth(170);
        HBox gapBox = new HBox(6, gapModeBox, gapField);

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

        batchBtn = new Button("批量运行");
        batchBtn.setOnAction(e -> startBatch());
        batchRunsField = new TextField(String.valueOf(BATCH_RUNS));
        batchRunsField.setPrefWidth(60);
        HBox batchBox = new HBox(6, new Label("批量次数："), batchRunsField, batchBtn);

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
        bar.add(new Label("额外财富（随机区间）："), 4, 1);
        bar.add(bonusBox, 5, 1);
        bar.add(new Label("社会感性程度："), 6, 1);
        bar.add(emotionBox, 7, 1);

        bar.add(new Label("斩杀线："), 0, 2);
        bar.add(thresholdField, 1, 2);
        bar.add(new Label("结合条件："), 2, 2);
        bar.add(gapBox, 3, 2);
        bar.add(batchBox, 4, 2);

        for (int col : new int[]{1, 3, 7}) {
            ColumnConstraints cc = new ColumnConstraints();
            cc.setHgrow(Priority.ALWAYS);
            bar.getColumnConstraints().add(cc);
        }

        Label rule = new Label(
                "规则：初始代三种类型（A>B / A=B / A<B）每类 N 个家庭、money 为 1~N，N 由“每类家庭数”给定；"
                + "双方 totalMoney 大于“斩杀线”，且满足“结合条件”才能结合："
                + "选“加数”要求 f1.aMoney > f2.bMoney + n，选“倍数”要求 f1.aMoney > n × f2.bMoney；"
                + "后代 totalMoney=f1.aMoney+f2.bMoney 且需大于“斩杀线”（默认 32，可自定义）；"
                + "“社会感性程度”是每对配对忽略全部配对条件、直接结合的概率（0~100%）；"
                + "“优惠”使每个新生家庭在家庭分配基础上额外获得财富，金额在给定区间内随机（给A/给B/平分）；"
                + "初始代中 A>B 家庭有一半 B 方缺失、A<B 家庭有一半 A 方缺失（缺 A 不能当父亲、缺 B 不能当母亲）；"
                + "某类型占比≥99% 即判定胜出，但不会中止运行，会一直跑到最大代数。");
        rule.setWrapText(true);
        rule.setMaxWidth(Double.MAX_VALUE);
        rule.setStyle("-fx-text-fill: #666666;");

        statusLabel = new Label("就绪：选择配对方式与继承方式后点击“开始运行”");
        statusLabel.setStyle("-fx-text-fill: #0050b3;");

        top.getChildren().addAll(bar, rule, statusLabel);
        root.setTop(top);

        // ---------- 中间：上下两个表格（可拖动分隔条调整高度） ----------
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

        SplitPane center = new SplitPane(genBox, detailBox);
        center.setOrientation(Orientation.VERTICAL);
        center.setDividerPositions(0.5);
        center.setPadding(new Insets(0, 10, 10, 10));
        root.setCenter(center);

        Scene scene = new Scene(root, 1440, 810);
        stage.setScene(scene);
        stage.setMinWidth(1280);
        stage.setMinHeight(720);
        stage.show();

        // 内容区始终保持 16:9（宽 : 高 = 16 : 9），拖动任意一边时另一边联动
        final double decoW = stage.getWidth() - scene.getWidth();   // 窗口边框宽度
        final double decoH = stage.getHeight() - scene.getHeight(); // 标题栏等高度
        boolean[] adjusting = {false};
        scene.widthProperty().addListener((o, ov, nv) -> {
            if (adjusting[0]) return;
            adjusting[0] = true;
            stage.setHeight(nv.doubleValue() * 9.0 / 16.0 + decoH);
            adjusting[0] = false;
        });
        scene.heightProperty().addListener((o, ov, nv) -> {
            if (adjusting[0]) return;
            adjusting[0] = true;
            stage.setWidth(nv.doubleValue() * 16.0 / 9.0 + decoW);
            adjusting[0] = false;
        });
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
                // 同时设置 -fx-background（决定选中时文字颜色的查表色），否则选中后是白字配浅色底
                setStyle(bg.isEmpty() ? "" : "-fx-background: " + bg + "; -fx-background-color: " + bg + ";");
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

    /** 读取并校验界面参数；校验失败时弹窗并返回 null */
    private SimParams readParams() {
        int maxGenerations;
        try {
            maxGenerations = Integer.parseInt(maxGenField.getText().trim());
            if (maxGenerations < 1) throw new NumberFormatException();
        } catch (NumberFormatException ex) {
            new Alert(Alert.AlertType.ERROR, "最大代数需要是正整数").showAndWait();
            return null;
        }

        int perType;
        try {
            perType = Integer.parseInt(countField.getText().trim());
            if (perType < 1 || perType > 100000) throw new NumberFormatException();
        } catch (NumberFormatException ex) {
            new Alert(Alert.AlertType.ERROR, "每类家庭数需要是 1~100000 的整数").showAndWait();
            return null;
        }

        double bonusMin;
        double bonusMax;
        try {
            bonusMin = Double.parseDouble(bonusMinField.getText().trim());
            bonusMax = Double.parseDouble(bonusMaxField.getText().trim());
            if (bonusMin < 0 || bonusMax < 0 || bonusMax < bonusMin
                    || Double.isNaN(bonusMin) || Double.isNaN(bonusMax)
                    || Double.isInfinite(bonusMin) || Double.isInfinite(bonusMax)) {
                throw new NumberFormatException();
            }
        } catch (NumberFormatException ex) {
            new Alert(Alert.AlertType.ERROR, "额外财富需要是非负数字，且最小值不能大于最大值").showAndWait();
            return null;
        }

        double threshold;
        try {
            threshold = Double.parseDouble(thresholdField.getText().trim());
            if (threshold < 0 || Double.isNaN(threshold) || Double.isInfinite(threshold)) {
                throw new NumberFormatException();
            }
        } catch (NumberFormatException ex) {
            new Alert(Alert.AlertType.ERROR, "斩杀线需要是非负数字").showAndWait();
            return null;
        }

        double gap;
        try {
            gap = Double.parseDouble(gapField.getText().trim());
            if (gap < 0 || Double.isNaN(gap) || Double.isInfinite(gap)) {
                throw new NumberFormatException();
            }
        } catch (NumberFormatException ex) {
            new Alert(Alert.AlertType.ERROR, "结合条件的 n 需要是非负数字").showAndWait();
            return null;
        }

        int batchRuns;
        try {
            batchRuns = Integer.parseInt(batchRunsField.getText().trim());
            if (batchRuns < 1 || batchRuns > 100000) throw new NumberFormatException();
        } catch (NumberFormatException ex) {
            new Alert(Alert.AlertType.ERROR, "批量次数需要是 1~100000 的整数").showAndWait();
            return null;
        }

        return new SimParams(pairingBox.getValue(), inheritBox.getValue(), maxGenerations, perType,
                favorBox.getValue(), bonusMin, bonusMax, (int) Math.round(emotionSlider.getValue()),
                threshold, gap, gapModeBox.getValue(), batchRuns);
    }

    private void startSimulation() {
        SimParams p = readParams();
        if (p == null) return;

        genTable.getItems().clear();
        detailTable.getItems().clear();

        setRunning(true);
        statusLabel.setText("模拟运行中……");

        stopFlag = new AtomicBoolean(false);
        worker = new Thread(() -> {
            try {
                FamilySimulation.run(p.pairing, p.inherit, p.maxGenerations, p.perType,
                        p.favor, p.bonusMin, p.bonusMax, p.emotionality, p.threshold, p.gap, p.gapMode,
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

    /** 批量运行：用当前参数连续跑用户指定次数，汇总每次的消失批次/胜者/最终规模 */
    private void startBatch() {
        SimParams p = readParams();
        if (p == null) return;

        genTable.getItems().clear();
        detailTable.getItems().clear();

        setRunning(true);
        statusLabel.setText("批量运行中：0/" + p.batchRuns);

        stopFlag = new AtomicBoolean(false);
        AtomicBoolean stop = stopFlag;
        final int totalRuns = p.batchRuns;

        worker = new Thread(() -> {
            List<BatchResult> results = new ArrayList<>(totalRuns);
            try {
                for (int i = 0; i < totalRuns && !stop.get(); i++) {
                    List<GenerationRecord> records = FamilySimulation.run(p.pairing, p.inherit,
                            p.maxGenerations, p.perType, p.favor, p.bonusMin, p.bonusMax,
                            p.emotionality, p.threshold, p.gap, p.gapMode, null, stop);
                    results.add(BatchResult.of(results.size() + 1, records));
                    final int done = results.size();
                    Platform.runLater(() ->
                            statusLabel.setText("批量运行中：" + done + "/" + totalRuns));
                }
                final List<BatchResult> snapshot = results;
                final boolean aborted = stop.get();
                Platform.runLater(() -> finishBatch(snapshot, aborted));
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    new Alert(Alert.AlertType.ERROR, "批量运行出错：" + ex).showAndWait();
                    statusLabel.setText("批量运行出错：" + ex.getMessage());
                    setRunning(false);
                });
            }
        }, "family-batch-worker");
        worker.setDaemon(true);
        worker.start();
    }

    private void finishBatch(List<BatchResult> results, boolean aborted) {
        setRunning(false);
        statusLabel.setText((aborted ? "批量运行已停止" : "批量运行完成")
                + "，共 " + results.size() + " 次");
        if (!results.isEmpty()) showBatchWindow(results);
    }

    /** 批量结果窗口：每次运行一行，顶部给出胜出次数、平均最终家庭数与平均运行批次 */
    private void showBatchWindow(List<BatchResult> results) {
        int[] winCount = new int[TYPES.length + 1];   // 末位计“无胜者”
        double totalFinal = 0;
        double totalGenSum = 0;
        for (BatchResult r : results) {
            totalFinal += r.finalCount;
            totalGenSum += r.totalGen;
            int idx = TYPES.length;
            for (int i = 0; i < TYPES.length; i++) {
                if (TYPES[i].equals(r.winner)) { idx = i; break; }
            }
            winCount[idx]++;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("共 ").append(results.size()).append(" 次　胜出次数：");
        for (int i = 0; i < TYPES.length; i++) {
            sb.append(TYPES[i]).append(" ").append(winCount[i]).append(" 次　");
        }
        sb.append("无胜者 ").append(winCount[TYPES.length]).append(" 次　")
          .append(String.format(Locale.US, "平均运行批次 %.2f　平均最终家庭数 %.1f",
                  totalGenSum / results.size(), totalFinal / results.size()));

        Label summary = new Label(sb.toString());
        summary.setWrapText(true);
        summary.setMaxWidth(Double.MAX_VALUE);
        summary.setStyle("-fx-text-fill: #0050b3;");

        TableView<BatchResult> table = new TableView<>();
        table.setColumnResizePolicy(TableView.UNCONSTRAINED_RESIZE_POLICY);
        table.getItems().addAll(results);

        String[] vanishTitles = {TYPES[0] + " 消失批次", TYPES[1] + " 消失批次", TYPES[2] + " 消失批次"};
        TableColumn<BatchResult, String> idxCol = new TableColumn<>("序号");
        idxCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().getIndexText()));
        idxCol.setPrefWidth(60);
        table.getColumns().add(idxCol);
        for (int i = 0; i < vanishTitles.length; i++) {
            final int k = i;
            TableColumn<BatchResult, String> col = new TableColumn<>(vanishTitles[i]);
            col.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().getVanishText(k)));
            col.setPrefWidth(150);
            table.getColumns().add(col);
        }
        TableColumn<BatchResult, String> winnerCol = new TableColumn<>("获胜类型");
        winnerCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().getWinnerText()));
        winnerCol.setPrefWidth(120);
        table.getColumns().add(winnerCol);
        TableColumn<BatchResult, String> totalGenCol = new TableColumn<>("总运行批次");
        totalGenCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().getTotalGenText()));
        totalGenCol.setPrefWidth(100);
        table.getColumns().add(totalGenCol);
        TableColumn<BatchResult, String> finalCol = new TableColumn<>("最终家庭总数");
        finalCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().getFinalCountText()));
        finalCol.setPrefWidth(130);
        table.getColumns().add(finalCol);

        table.setRowFactory(tv -> new TableRow<BatchResult>() {
            @Override
            protected void updateItem(BatchResult r, boolean empty) {
                super.updateItem(r, empty);
                // 同时设置 -fx-background，避免选中后文字颜色变成白色而看不清
                setStyle(empty || r == null || r.winner == null ? ""
                        : "-fx-background: #f6ffed; -fx-background-color: #f6ffed;");
            }
        });

        VBox box = new VBox(8, summary, table);
        box.setPadding(new Insets(10));
        VBox.setVgrow(table, Priority.ALWAYS);

        Stage stage = new Stage();
        stage.setTitle("批量运行统计（" + results.size() + " 次）");
        stage.setScene(new Scene(box, 920, 620));
        stage.setMinWidth(760);
        stage.setMinHeight(400);
        stage.show();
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
        batchBtn.setDisable(running);
        pairingBox.setDisable(running);
        inheritBox.setDisable(running);
        maxGenField.setDisable(running);
        countField.setDisable(running);
        favorBox.setDisable(running);
        bonusMinField.setDisable(running);
        bonusMaxField.setDisable(running);
        thresholdField.setDisable(running);
        gapField.setDisable(running);
        gapModeBox.setDisable(running);
        batchRunsField.setDisable(running);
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
