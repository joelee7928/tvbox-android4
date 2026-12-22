package com.github.tvbox.osc.util;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * MoonTVPlus 去广告规则的 Java 移植（纯逻辑，无 Android 依赖）。
 *
 * <p>来源：MoonTVPlus {@code src/lib/hls-ad-filter.client.ts} 的
 * {@code filterAdsFromM3U8} 与 {@code src/app/api/proxy-m3u8/route.ts} 的
 * {@code filterAdsFromM3U8Default}，两处默认规则一致：
 * <ol>
 *   <li>删除所有 {@code #EXT-X-DISCONTINUITY} 行；</li>
 *   <li>{@code #EXTINF} 的下一行分段 URL（小写后）包含广告关键字时，
 *       EXTINF 行与 URL 行一起删除。关键字见 {@link #DEFAULT_AD_KEYWORDS}。</li>
 * </ol>
 *
 * <p>相对原实现做的健壮性增强（均可通过 {@link Options} 关闭/调整）：
 * <ul>
 *   <li>EXTINF 与 URL 之间夹有 {@code #EXT-X-BYTERANGE} /
 *       {@code #EXT-X-PROGRAM-DATE-TIME} 等分段级标签时，仍能识别并一并删除，
 *       不留孤儿标签（原实现只看紧邻下一行）；</li>
 *   <li>可选把相对分段/子清单/KEY/MAP 的 URI 按 baseUrl 转绝对地址，
 *       这样过滤后的文本可以挂到本地代理（如 Box 的 RemoteServer /m3u8）上播放，
 *       相对地址不会错解析到 127.0.0.1；</li>
 *   <li>可选的少数派域名启发式（默认关）：某一域名占分段 &gt;=80% 且其它域名
 *       分段数很少时，把少数派域名分段当广告。思路对应 Box 现有
 *       {@code M3U8.removeMinorityUrl} 的域名分支，但默认关闭以免误删多 CDN 正片；</li>
 *   <li>安全阀：若规则会删掉全部分段，放弃过滤、原样返回（仅做绝对化）；</li>
 *   <li>返回统计（删了几段），便于上层打日志/提示。</li>
 * </ul>
 *
 * <p>接入 Box 时给文件加上 {@code package com.github.tvbox.osc.util;} 即可，
 * 本独立版本不带 package 以便直接 javac 运行测试。
 */
public final class AdBlockM3u8 {

    /** MoonTVPlus 默认广告关键字（对分段 URL 小写后做子串匹配）。 */
    public static final List<String> DEFAULT_AD_KEYWORDS = Arrays.asList(
            "sponsor",
            "/ad/",
            "/ads/",
            "advert",
            "advertisement",
            "/adjump",
            "redtraffic"
    );

    private static final Pattern URI_ATTR = Pattern.compile("URI=\"([^\"]*)\"");

    private AdBlockM3u8() {
    }

    public enum DiscontinuityPolicy {
        /** MoonTVPlus 原行为：无条件删除所有 #EXT-X-DISCONTINUITY。 */
        REMOVE_ALL,
        /** 只删除紧邻被删广告段前/后的 DISCONTINUITY，保留正片自身的。 */
        REMOVE_ADJACENT_TO_REMOVED,
        /** 全部保留。 */
        KEEP
    }

    public static final class Options {
        /** 广告关键字（子串、大小写不敏感）。null 表示用默认表。 */
        public List<String> adKeywords = null;
        /** 在默认表之外追加的关键字（adKeywords 非 null 时忽略）。 */
        public List<String> extraAdKeywords = null;
        public DiscontinuityPolicy discontinuityPolicy = DiscontinuityPolicy.REMOVE_ALL;
        /** 有 baseUrl 时是否把相对 URI 转绝对。 */
        public boolean absolutizeUrls = true;
        /** 少数派域名启发式，默认关。 */
        public boolean enableMinorityHostFilter = false;
        /** 主域名分段占比下限（Box 现有实现同为 0.8）。 */
        public double minorityDominantRatio = 0.8;
        /** 少数派域名分段数上限，超过则认为是正片多域名不删（Box 现有实现同为 15）。 */
        public int minorityMaxSegmentsPerHost = 15;
        /** 分段总数低于此值不启用少数派启发式，避免短片误判。 */
        public int minorityMinTotalSegments = 20;

        public Options copy() {
            Options o = new Options();
            o.adKeywords = adKeywords == null ? null : new ArrayList<>(adKeywords);
            o.extraAdKeywords = extraAdKeywords == null ? null : new ArrayList<>(extraAdKeywords);
            o.discontinuityPolicy = discontinuityPolicy;
            o.absolutizeUrls = absolutizeUrls;
            o.enableMinorityHostFilter = enableMinorityHostFilter;
            o.minorityDominantRatio = minorityDominantRatio;
            o.minorityMaxSegmentsPerHost = minorityMaxSegmentsPerHost;
            o.minorityMinTotalSegments = minorityMinTotalSegments;
            return o;
        }
    }

    public static final class Result {
        public final String content;
        public final int totalSegments;
        public final int removedSegments;
        public final int removedDiscontinuities;

        Result(String content, int totalSegments, int removedSegments, int removedDiscontinuities) {
            this.content = content;
            this.totalSegments = totalSegments;
            this.removedSegments = removedSegments;
            this.removedDiscontinuities = removedDiscontinuities;
        }
    }

    /** 一个媒体分段在行数组中的范围：[extinfIndex, uriIndex]。 */
    private static final class Segment {
        final int extinfIndex;
        final int uriIndex;
        final String uri;

        Segment(int extinfIndex, int uriIndex, String uri) {
            this.extinfIndex = extinfIndex;
            this.uriIndex = uriIndex;
            this.uri = uri;
        }
    }

    /** 等价于 MoonTVPlus filterAdsFromM3U8(type, m3u8Content) 的默认规则。 */
    public static String filter(String m3u8Content) {
        return filter(null, m3u8Content, null).content;
    }

    /**
     * @param baseUrl     原始 m3u8 的完整 URL（用于相对地址绝对化与域名统计），可为 null
     * @param m3u8Content m3u8 文本；null/空/非 #EXTM3U 开头时原样返回，调用方自行回退原地址
     */
    public static String filter(String baseUrl, String m3u8Content) {
        return filter(baseUrl, m3u8Content, null).content;
    }

    public static Result filter(String baseUrl, String m3u8Content, Options options) {
        Options opt = options == null ? new Options() : options;
        if (m3u8Content == null || m3u8Content.isEmpty()) {
            return new Result(m3u8Content, 0, 0, 0);
        }
        String normalized = m3u8Content.replace("\r\n", "\n").replace('\r', '\n');
        if (!normalized.trim().startsWith("#EXTM3U")) {
            return new Result(m3u8Content, 0, 0, 0);
        }

        String[] lines = normalized.split("\n", -1);
        List<Segment> segments = findSegments(lines);
        List<String> keywords = effectiveKeywords(opt);

        Set<Integer> removeLines = new HashSet<>();
        int removedSegments = 0;
        for (Segment seg : segments) {
            if (isAdSegmentUrl(seg.uri, keywords)) {
                markSegmentRemoved(seg, removeLines);
                removedSegments++;
            }
        }

        if (opt.enableMinorityHostFilter && segments.size() >= opt.minorityMinTotalSegments) {
            removedSegments += markMinorityHostSegments(baseUrl, segments, opt, removeLines);
        }

        // 安全阀：全删光说明规则误判（或整表都是广告），放弃过滤。
        if (!segments.isEmpty() && removedSegments >= segments.size()) {
            removeLines.clear();
            removedSegments = 0;
        }

        int removedDiscontinuities = applyDiscontinuityPolicy(lines, segments, removeLines, opt);

        StringBuilder sb = new StringBuilder(normalized.length());
        for (int i = 0; i < lines.length; i++) {
            if (removeLines.contains(i)) continue;
            String line = lines[i];
            if (opt.absolutizeUrls && baseUrl != null && !baseUrl.isEmpty()) {
                line = absolutizeLine(baseUrl, line);
            }
            sb.append(line);
            if (i < lines.length - 1) sb.append('\n');
        }
        return new Result(sb.toString(), segments.size(), removedSegments, removedDiscontinuities);
    }

    /** 分段 URL 是否命中广告关键字（大小写不敏感子串匹配，与 MoonTVPlus 一致）。 */
    public static boolean isAdSegmentUrl(String url, List<String> keywords) {
        if (url == null || keywords == null) return false;
        String lower = url.toLowerCase(Locale.ROOT);
        for (String kw : keywords) {
            if (kw != null && !kw.isEmpty() && lower.contains(kw.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private static List<String> effectiveKeywords(Options opt) {
        if (opt.adKeywords != null) return opt.adKeywords;
        if (opt.extraAdKeywords == null || opt.extraAdKeywords.isEmpty()) return DEFAULT_AD_KEYWORDS;
        List<String> merged = new ArrayList<>(DEFAULT_AD_KEYWORDS);
        merged.addAll(opt.extraAdKeywords);
        return merged;
    }

    /**
     * 找出所有媒体分段。EXTINF 后允许夹分段级标签/空行，直到第一个非 # 行作为 URI。
     * 主清单的 #EXT-X-STREAM-INF 变体 URI 不是分段，不在此列（不会被关键字误删，
     * 子清单应在代理层递归再过滤，与 MoonTVPlus resolveM3u8Links 的做法一致）。
     */
    private static List<Segment> findSegments(String[] lines) {
        List<Segment> segments = new ArrayList<>();
        int pendingExtinf = -1;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.startsWith("#EXTINF:")) {
                pendingExtinf = i;
            } else if (line.isEmpty() || line.startsWith("#")) {
                // 分段级标签（BYTERANGE/PROGRAM-DATE-TIME 等）或空行：继续等 URI。
                // 但新的 STREAM-INF/ENDLIST 出现说明前面的 EXTINF 没有 URI，作废。
                if (line.startsWith("#EXT-X-STREAM-INF") || line.startsWith("#EXT-X-ENDLIST")) {
                    pendingExtinf = -1;
                }
            } else {
                if (pendingExtinf >= 0) {
                    segments.add(new Segment(pendingExtinf, i, line));
                    pendingExtinf = -1;
                }
            }
        }
        return segments;
    }

    private static void markSegmentRemoved(Segment seg, Set<Integer> removeLines) {
        // EXTINF 到 URI 之间的行都是该分段专属（BYTERANGE/PROGRAM-DATE-TIME/空行），一并删。
        // EXTINF 之前的 #EXT-X-KEY/#EXT-X-MAP 可能作用于后续保留分段，不删。
        for (int i = seg.extinfIndex; i <= seg.uriIndex; i++) {
            removeLines.add(i);
        }
    }

    private static int markMinorityHostSegments(String baseUrl, List<Segment> segments,
                                                 Options opt, Set<Integer> removeLines) {
        Map<String, Integer> hostCount = new HashMap<>();
        Map<Segment, String> segHost = new HashMap<>();
        for (Segment seg : segments) {
            String host = hostOf(resolve(baseUrl, seg.uri));
            if (host == null) return 0; // 有分段解析不出域名，整体放弃启发式
            segHost.put(seg, host);
            Integer c = hostCount.get(host);
            hostCount.put(host, c == null ? 1 : c + 1);
        }
        if (hostCount.size() <= 1) return 0;

        String dominantHost = null;
        int dominantCount = 0;
        for (Map.Entry<String, Integer> e : hostCount.entrySet()) {
            if (e.getValue() > dominantCount) {
                dominantCount = e.getValue();
                dominantHost = e.getKey();
            }
        }
        if (dominantCount < segments.size() * opt.minorityDominantRatio) return 0;

        int removed = 0;
        for (Segment seg : segments) {
            String host = segHost.get(seg);
            if (host.equals(dominantHost)) continue;
            if (hostCount.get(host) > opt.minorityMaxSegmentsPerHost) continue;
            if (removeLines.contains(seg.uriIndex)) continue; // 已被关键字删掉
            markSegmentRemoved(seg, removeLines);
            removed++;
        }
        return removed;
    }

    private static int applyDiscontinuityPolicy(String[] lines, List<Segment> segments,
                                                Set<Integer> removeLines, Options opt) {
        if (opt.discontinuityPolicy == DiscontinuityPolicy.KEEP) return 0;
        int removed = 0;
        if (opt.discontinuityPolicy == DiscontinuityPolicy.REMOVE_ALL) {
            for (int i = 0; i < lines.length; i++) {
                if (lines[i].contains("#EXT-X-DISCONTINUITY") && removeLines.add(i)) removed++;
            }
            return removed;
        }
        // REMOVE_ADJACENT_TO_REMOVED：广告段通常被 DISCONTINUITY 包夹，
        // 删掉紧贴被删段上方（跳过空行/KEY/MAP）与下方第一行的 DISCONTINUITY。
        for (Segment seg : segments) {
            if (!removeLines.contains(seg.uriIndex)) continue;
            for (int i = seg.extinfIndex - 1; i >= 0; i--) {
                String t = lines[i].trim();
                if (t.isEmpty() || t.startsWith("#EXT-X-KEY") || t.startsWith("#EXT-X-MAP")) continue;
                if (t.contains("#EXT-X-DISCONTINUITY") && removeLines.add(i)) removed++;
                break;
            }
            for (int i = seg.uriIndex + 1; i < lines.length; i++) {
                String t = lines[i].trim();
                if (t.isEmpty()) continue;
                if (t.contains("#EXT-X-DISCONTINUITY") && removeLines.add(i)) removed++;
                break;
            }
        }
        return removed;
    }

    private static String absolutizeLine(String baseUrl, String line) {
        String trimmed = line.trim();
        if (trimmed.isEmpty()) return line;
        if (trimmed.startsWith("#")) {
            // #EXT-X-KEY / #EXT-X-MAP / #EXT-X-MEDIA 等的 URI="..." 属性
            Matcher m = URI_ATTR.matcher(line);
            if (!m.find()) return line;
            String resolved = resolve(baseUrl, m.group(1));
            return resolved == null ? line
                    : line.substring(0, m.start(1)) + resolved + line.substring(m.end(1));
        }
        String resolved = resolve(baseUrl, trimmed);
        return resolved == null ? line : resolved;
    }

    /** 相对 URI 按 base 解析；已是绝对地址或解析失败时返回原样/ null。 */
    static String resolve(String baseUrl, String uri) {
        if (uri == null || uri.isEmpty()) return uri;
        String lower = uri.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")
                || lower.startsWith("data:") || lower.startsWith("skd://")) {
            return uri;
        }
        if (baseUrl == null || baseUrl.isEmpty()) return null;
        try {
            return new URI(baseUrl).resolve(uri).toString();
        } catch (Exception e) {
            return null;
        }
    }

    private static String hostOf(String url) {
        if (url == null) return null;
        try {
            String host = new URI(url).getHost();
            return host == null ? null : host.toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            return null;
        }
    }
}
