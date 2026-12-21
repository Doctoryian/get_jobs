package com.getjobs.application.service;

import java.text.Normalizer;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;

/** 仅用于四平台投递分析。所有金额换算为 K/月；薪数是福利信息，不乘入月薪。 */
final class AnalyticsSalary {
    private AnalyticsSalary() {}

    private static final String AMOUNT = "(\\d{1,9}(?:\\.\\d{1,4})?)([Kk千万元]?)";
    private static final Pattern PAY = Pattern.compile(
            "(月薪|年薪)?" + AMOUNT + "(?:[-~–—至到]" + AMOUNT + ")?(?:/(月|年))?"
                    + "(?:[·•×xX*]?\\d{1,2}(?:[-~至]\\d{1,2})?薪)?");
    private static final Pattern SPACES = Pattern.compile("\\s+");

    private static double inK(String amount, String unit) {
        double value = Double.parseDouble(amount);
        return switch (unit) {
            case "元" -> value / 1000;
            case "万" -> value * 10;
            default -> value;
        };
    }

    static Double midpoint(String raw) {
        if (raw == null || raw.length() > 100) return null;
        String text = SPACES.matcher(Normalizer.normalize(raw, Normalizer.Form.NFKC)).replaceAll("")
                .replace("万元", "万").replace("千元", "千");
        var match = PAY.matcher(text);
        if (!match.matches()) return null;
        String prefix = match.group(1), period = match.group(6);
        if (prefix != null && period != null && !prefix.startsWith(period)) return null;
        String lowUnit = match.group(3), highUnit = match.group(5);
        if (lowUnit.isEmpty()) lowUnit = highUnit;
        if (lowUnit == null || lowUnit.isEmpty() || highUnit != null && highUnit.isEmpty()) return null;
        double low = inK(match.group(2), lowUnit);
        double high = highUnit == null ? low : inK(match.group(4), highUnit);
        if (low <= 0 || high < low) return null;
        boolean annual = "年薪".equals(prefix) || "年".equals(period);
        return (low + high) / (annual ? 24 : 2);
    }

    static <T> List<T> matching(List<T> rows, Function<T, String> salary, Double min, Double max) {
        if (min == null && max == null) return rows;
        return rows.stream().filter(row -> {
            Double value = midpoint(salary.apply(row));
            return value != null && (min == null || value >= min) && (max == null || value <= max);
        }).toList();
    }

    record Bucket(String bucket, long value) {}
    record Summary(Double average, List<Bucket> buckets) {}

    static <T> Summary summarize(List<T> rows, Function<T, String> salary) {
        long[] counts = new long[5];
        double sum = 0;
        int samples = 0;
        for (T row : rows) {
            Double value = midpoint(salary.apply(row));
            if (value == null) continue;
            sum += value;
            samples++;
            counts[value < 10 ? 0 : value < 15 ? 1 : value < 20 ? 2 : value < 25 ? 3 : 4]++;
        }
        Double average = samples == 0 ? null : Math.round(sum * 100 / samples) / 100.0;
        return new Summary(average, List.of(new Bucket("0-10K", counts[0]), new Bucket("10-15K", counts[1]),
                new Bucket("15-20K", counts[2]), new Bucket("20-25K", counts[3]), new Bucket(">=25K", counts[4])));
    }
}
