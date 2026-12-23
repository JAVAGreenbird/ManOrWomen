import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * 无界面批量报告：按指定参数矩阵各运行 1000 次，统计胜出次数/消失情况/平均批次，输出 xlsx。
 * 复用 FamilySimulation 的 run 与 Xlsx，保证与界面结果口径一致。
 */
public class FamilyReport {

    static final int RUNS = 1000;
    static final int MAX_GEN = 18;
    static final int PER_TYPE = 1000;
    static final double THRESHOLD = 100;

    static final FamilySimulation.PairingMode PAIRING = FamilySimulation.PairingMode.RANDOM;

    /** 一个待统计的配置组合 */
    static final class Task {
        final String label;
        final FamilySimulation.InheritMode inherit;
        final FamilySimulation.FavorMode favor;
        final double gap;
        final FamilySimulation.GapMode gapMode;
        final double bonusMax;
        final int emotionality;

        final int[] win = new int[4];          // 三类胜出次数 + 无胜者
        final int[] vanishCount = new int[3];  // 该类型消失过的运行数
        final long[] vanishSum = new long[3];  // 消失批次的累加（仅消失的运行）
        long genSum;
        long finalSum;

        Task(String label, FamilySimulation.InheritMode inherit, FamilySimulation.FavorMode favor,
             double gap, FamilySimulation.GapMode gapMode, double bonusMax, int emotionality) {
            this.label = label;
            this.inherit = inherit;
            this.favor = favor;
            this.gap = gap;
            this.gapMode = gapMode;
            this.bonusMax = bonusMax;
            this.emotionality = emotionality;
        }

        void runAll() {
            for (int i = 0; i < RUNS; i++) {
                List<FamilySimulation.GenerationRecord> records = FamilySimulation.run(
                        PAIRING, inherit, MAX_GEN, PER_TYPE, favor, 0, bonusMax,
                        emotionality, THRESHOLD, gap, gapMode, null, null);
                FamilySimulation.BatchResult r = FamilySimulation.BatchResult.of(i + 1, records);
                int idx = 3;
                for (int t = 0; t < 3; t++) {
                    if (FamilySimulation.TYPES[t].equals(r.winner)) { idx = t; break; }
                }
                win[idx]++;
                for (int t = 0; t < 3; t++) {
                    if (r.vanishGen[t] >= 0) {
                        vanishCount[t]++;
                        vanishSum[t] += r.vanishGen[t];
                    }
                }
                genSum += r.totalGen;
                finalSum += r.finalCount;
            }
        }

        Object[] row() {
            List<Object> cells = new ArrayList<>();
            cells.add(label);
            cells.add(RUNS);
            for (int t = 0; t < 3; t++) cells.add(win[t]);
            cells.add(win[3]);
            cells.add(round(genSum / (double) RUNS));
            cells.add(round(finalSum / (double) RUNS));
            for (int t = 0; t < 3; t++) {
                cells.add(vanishCount[t]);
                cells.add(vanishCount[t] == 0 ? "—" : round(vanishSum[t] / (double) vanishCount[t]));
            }
            return cells.toArray();
        }
    }

    static Object[] header() {
        return new Object[]{"配置", "运行次数",
                "A>B 胜出", "A=B 胜出", "A<B 胜出", "无胜者",
                "平均运行批次", "平均最终家庭数",
                "A>B 消失次数", "A>B 平均消失批次",
                "A=B 消失次数", "A=B 平均消失批次",
                "A<B 消失次数", "A<B 平均消失批次"};
    }

    static Number round(double v) {
        double x = Math.round(v * 100.0) / 100.0;
        if (x == Math.rint(x) && Math.abs(x) < 1e15) return (long) x;
        return x;
    }

    public static void main(String[] args) throws Exception {
        long start = System.currentTimeMillis();

        Map<String, List<Task>> sheets = new LinkedHashMap<>();

        // ---------- 第 1 页：八种继承方式（额外财富 0~100，感性 0）----------
        List<Task> page1 = new ArrayList<>();
        for (FamilySimulation.InheritMode mode : FamilySimulation.InheritMode.values()) {
            page1.add(new Task(mode.toString(), mode, FamilySimulation.FavorMode.NONE,
                    0, FamilySimulation.GapMode.ADD, 100, 0));
        }
        sheets.put("1-继承方式", page1);

        // 之后统一：继承=偏心A=B，额外财富 0~200
        FamilySimulation.InheritMode inherit = FamilySimulation.InheritMode.BIAS_EQ;
        FamilySimulation.GapMode[] gapModes = {
                FamilySimulation.GapMode.ADD, FamilySimulation.GapMode.MULTIPLY, FamilySimulation.GapMode.MULTIPLY};
        double[] gaps = {100, 3.33, 0.5};
        String[] gapLabels = {"A>B+100", "A>3.33×B", "A>0.5×B"};
        FamilySimulation.FavorMode[] favors = {
                FamilySimulation.FavorMode.A, FamilySimulation.FavorMode.B, FamilySimulation.FavorMode.EQUAL};
        String[] favorLabels = {"优惠A", "优惠B", "平等优惠"};

        int page = 2;
        for (int emotion : new int[]{0, 20, 50, 80, 100}) {
            List<Task> tasks = new ArrayList<>();
            for (int g = 0; g < gaps.length; g++) {
                for (int f = 0; f < favors.length; f++) {
                    tasks.add(new Task(gapLabels[g] + " × " + favorLabels[f], inherit, favors[f],
                            gaps[g], gapModes[g], 200, emotion));
                }
            }
            sheets.put(page + "-" + (emotion == 0 ? "结合条件×优惠(感性0)" : "结合条件×优惠(感性" + emotion + ")"), tasks);
            page++;
        }

        // ---------- 并行执行 ----------
        int threads = Math.max(2, Runtime.getRuntime().availableProcessors() - 1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        System.out.println("并行线程：" + threads + "，总配置数：" + count(sheets) + "，每次运行 " + RUNS + " 轮");

        List<Future<?>> futures = new ArrayList<>();
        for (List<Task> tasks : sheets.values()) {
            for (Task task : tasks) {
                futures.add(pool.submit(task::runAll));
            }
        }
        for (Future<?> f : futures) f.get();
        pool.shutdown();

        // ---------- 输出 xlsx ----------
        FamilySimulation.Xlsx xlsx = new FamilySimulation.Xlsx();
        for (Map.Entry<String, List<Task>> entry : sheets.entrySet()) {
            List<Object[]> rows = new ArrayList<>();
            rows.add(header());
            for (Task task : entry.getValue()) rows.add(task.row());
            xlsx.addSheet(entry.getKey(), rows);
        }
        Path out = Path.of("family_report.xlsx");
        xlsx.write(out);

        // ---------- 控制台摘要 ----------
        for (Map.Entry<String, List<Task>> entry : sheets.entrySet()) {
            System.out.println("\n=== " + entry.getKey() + " ===");
            for (Task t : entry.getValue()) {
                System.out.printf(Locale.US,
                        "%-24s 胜出[%d/%d/%d] 无胜者%d 平均批次%.2f 平均最终%.2f%n",
                        t.label, t.win[0], t.win[1], t.win[2], t.win[3],
                        t.genSum / (double) RUNS, t.finalSum / (double) RUNS);
            }
        }
        System.out.println("\n已写入 " + out.toAbsolutePath() + "，耗时 "
                + (System.currentTimeMillis() - start) / 1000.0 + " 秒");
    }

    static int count(Map<String, List<Task>> sheets) {
        int n = 0;
        for (List<Task> tasks : sheets.values()) n += tasks.size();
        return n;
    }
}
