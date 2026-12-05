package com.lynx.ad.modules.delivery.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.lynx.ad.modules.delivery.domain.model.CreationState;
import java.util.*;

/** The platform determines membership; the saved edit determines the order within each title type. */
final class PublishedTitleOrder {
    private PublishedTitleOrder() {}

    static List<JsonNode> from(JsonNode platformRows,CreationState.TitlePool saved) {
        var rows=new ArrayList<JsonNode>();
        platformRows.forEach(rows::add);
        if(saved==null||rows.size()<2)return rows;
        var ordinary=new ArrayList<JsonNode>();
        var cards=new ArrayList<JsonNode>();
        for(var row:rows)(isCard(row)?cards:ordinary).add(row);
        sort(ordinary,saved.customTitles);
        sort(cards,saved.cardTitles);
        var ordinaryRows=ordinary.iterator();
        var cardRows=cards.iterator();
        // Preserve the platform's split between types and every native row, including duplicates.
        rows.replaceAll(row->(isCard(row)?cardRows:ordinaryRows).next());
        return rows;
    }

    static boolean isCard(JsonNode row) {
        return "COMMODITY_CARD".equals(row.path("title_type").asText());
    }

    private static void sort(List<JsonNode> rows,List<String> saved) {
        if(saved.isEmpty())return;
        var ranks=new HashMap<String,Integer>();
        for(int i=0;i<saved.size();i++)ranks.putIfAbsent(saved.get(i),i);
        // Stable sort leaves any newly bound platform titles at the end in their native order.
        rows.sort(Comparator.comparingInt(row->ranks.getOrDefault(row.path("title").asText(),Integer.MAX_VALUE)));
    }
}
