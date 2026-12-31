package com.checker.service.archive;

import com.checker.archive.ComicInfo;
import com.checker.entity.EhGalleriesEntity;
import com.checker.manager.collection.GallerySeriesPlacementService.SeriesPlacement;
import com.checker.shared.Constants;

import java.util.ArrayList;
import java.util.List;

/** 统一画廊作者和标签的映射，按导入来源保留系列与序号。 */
public final class ComicInfoFactory {
    private ComicInfoFactory() {}

    public static ComicInfo forImport(EhGalleriesEntity gallery, SeriesPlacement placement) {
        return build(gallery, placement.seriesName(), placement.number(), false);
    }

    public static ComicInfo forSeriesSync(EhGalleriesEntity gallery, SeriesPlacement placement) {
        return build(gallery, placement.seriesName(), placement.number(), true);
    }

    public static ComicInfo forRepair(EhGalleriesEntity gallery) {
        return build(gallery, Constants.KOMGA_TARGET_SERIES, null, true);
    }

    private static ComicInfo build(EhGalleriesEntity gallery, String series, Integer number, boolean skipNullTags) {
        List<String> writers = new ArrayList<>();
        List<String> tags = new ArrayList<>();
        if (gallery.getTags() != null) {
            for (String tag : gallery.getTags()) {
                // 旧归档允许缺失标签，新导入仍按原规则拒绝异常数据。
                if (skipNullTags && tag == null) continue;
                if (tag.startsWith("artist:") || tag.startsWith("group:")) {
                    writers.add(tag.substring(tag.indexOf(':') + 1));
                } else {
                    tags.add(tag);
                }
            }
        }
        return ComicInfo.builder().title(gallery.getTitle()).series(series).number(number)
                .summary(gallery.getSummary()).writers(writers).tags(tags).build();
    }
}
