package com.checker.manager.collection;

import com.checker.shared.Constants;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

/** 根据本地合集关系计算书籍在 Komga 中的系列名称、相对目录和排序编号。 */
@Service
public class GallerySeriesPlacementService {
    private final JdbcTemplate jdbcTemplate;

    /**
     * 注入数据库访问模板。
     *
     * @param jdbcTemplate 用于读取合集关系的数据库模板
     */
    public GallerySeriesPlacementService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 读取画廊的合集关系，计算目标系列目录、编号及用于判断是否需要同步的签名。
     *
     * @return 画廊的系列定位结果；没有合集关系时返回未分配结果
     */
    public SeriesPlacement resolve(Long gid) {
        List<SeriesPlacement> rows = jdbcTemplate.query("""
                SELECT c.id, c.name, i.sort_order
                FROM eh_gallery_collection_items i
                JOIN eh_gallery_collections c ON c.id = i.collection_id
                WHERE i.gid = ?
                """, (rs, row) -> new SeriesPlacement(
                rs.getLong("id"), rs.getString("name"), safeDirectory(rs.getString("name")),
                rs.getInt("sort_order") + 1,
                rs.getLong("id") + ":" + rs.getString("name") + ":" + rs.getInt("sort_order")), gid);
        return rows.isEmpty()
                ? new SeriesPlacement(null, Constants.KOMGA_TARGET_SERIES, "", null, "UNASSIGNED")
                : rows.get(0);
    }

    /**
     * 拒绝路径分隔符、越界名称和不兼容字符，使合集名称可安全用作单个目录名。
     *
     * @param name 合集名称
     * @return 可安全用作目录名的合集名称
     * @throws IllegalArgumentException 名称为空、包含不支持字符或长度超过限制时抛出
     */
    public static String safeDirectory(String name) {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("合集名称不能为空");
        String value = name.trim();
        if (value.matches(".*[<>:\"/\\\\|?*\\p{Cntrl}].*") || value.endsWith(".") || value.endsWith(" ")
                || value.equals(".") || value.equals("..")) {
            throw new IllegalArgumentException("合集名称包含群晖文件夹不支持的字符");
        }
        if (value.length() > 120) throw new IllegalArgumentException("合集名称不能超过 120 个字符");
        return value;
    }

    /** 记录一次系列定位结果；签名用来识别合集名称、顺序或成员关系是否变化。 */
    public record SeriesPlacement(Long collectionId, String seriesName, String relativeDirectory,
                                  Integer number, String signature) {
    }
}
