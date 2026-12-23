import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 全组合配对汇总报告：每类 3 家、斩杀线 0、最大代数 6，
 * 八种继承方式各运行 1 次，输出单表汇总：胜出类型、运行批次、最终家庭数，
 * 以及最后一代三类家庭的占比。
 */
public class FamilyReportAll {

    static final int MAX_GEN = 6;
    static final int PER_TYPE = 3;
    static final double THRESHOLD = 0;

    static final Map<FamilySimulation.InheritMode, String> NAMES = new LinkedHashMap<>();

    static {
        NAMES.put(FamilySimulation.InheritMode.FATHER, "继承父亲（A）");
        NAMES.put(FamilySimulation.InheritMode.MOTHER, "继承母亲（B）");
        NAMES.put(FamilySimulation.InheritMode.PARENT, "随机继承父亲或母亲");
        NAMES.put(FamilySimulation.InheritMode.WEALTH, "按上一代财富比例随机");
        NAMES.put(FamilySimulation.InheritMode.EQUAL, "完全随机");
        NAMES.put(FamilySimulation.InheritMode.BIAS_GT, "偏心 A>B（50%/25%/25%）");
        NAMES.put(FamilySimulation.InheritMode.BIAS_EQ, "偏心 A=B（50%/25%/25%）");
        NAMES.put(FamilySimulation.InheritMode.BIAS_LT, "偏心 A<B（50%/25%/25%）");
    }

    public static void main(String[] args) throws Exception {
        long start = System.currentTimeMillis();

        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[]{"继承方式", "胜出类型", "运行批次", "最终家庭数",
                "A>B占比", "A=B占比", "A<B占比", "结束状态"});

        for (Map.Entry<FamilySimulation.InheritMode, String> entry : NAMES.entrySet()) {
            FamilySimulation.InheritMode mode = entry.getKey();

            List<FamilySimulation.GenerationRecord> records = FamilySimulation.run(
                    FamilySimulation.PairingMode.ALL, mode, MAX_GEN, PER_TYPE,
                    FamilySimulation.FavorMode.NONE, 0, 0,
                    0, THRESHOLD, 0, FamilySimulation.GapMode.ADD, null, null);

            FamilySimulation.BatchResult r = FamilySimulation.BatchResult.of(1, records);
            FamilySimulation.GenerationRecord last = records.get(records.size() - 1);

            String a = "0.00%", b = "0.00%", c = "0.00%";
            if (last.getCount() > 0) {
                a = pct((double) last.getCount(0) / last.getCount());
                b = pct((double) last.getCount(1) / last.getCount());
                c = pct((double) last.getCount(2) / last.getCount());
            }

            rows.add(new Object[]{entry.getValue(), r.getWinnerText(), r.totalGen, r.finalCount,
                    a, b, c, last.getStatus()});
            System.out.println("完成：" + entry.getValue());
        }

        FamilySimulation.Xlsx xlsx = new FamilySimulation.Xlsx();
        xlsx.addSheet("全组合-汇总", rows);
        Path out = Path.of("family_report_all_summary.xlsx");
        xlsx.write(out);

        System.out.println();
        for (Object[] row : rows) {
            System.out.println(String.join(" | ",
                    String.valueOf(row[0]), String.valueOf(row[1]), String.valueOf(row[2]),
                    String.valueOf(row[3]), String.valueOf(row[4]), String.valueOf(row[5]),
                    String.valueOf(row[6]), String.valueOf(row[7])));
        }
        System.out.println("\n已写入 " + out.toAbsolutePath()
                + "，耗时 " + (System.currentTimeMillis() - start) / 1000.0 + " 秒");
    }

    static String pct(double ratio) {
        return String.format("%.2f%%", ratio * 100);
    }
}
