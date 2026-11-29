package cellar.server;

import cellar.core.CellAddress;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class JsonTest {

    @Test
    void writesWhatTheBrowserReads() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("n", 3.0);
        map.put("f", 0.25);
        map.put("s", "a \"quote\"\n\tand \\ slash");
        map.put("list", List.of(true, 1, "x"));
        map.put("none", null);
        assertEquals("{\"n\":3,\"f\":0.25,\"s\":\"a \\\"quote\\\"\\n\\tand \\\\ slash\",\"list\":[true,1,\"x\"],\"none\":null}",
                Json.write(map));
    }

    @Test
    void roundTrips() {
        String text = "{\"edits\":[{\"ref\":\"B4\",\"raw\":\"=SUM(A1:A3) & \\\"\\u00e9\\\"\"}],\"n\":-1.5e2,\"ok\":false,\"z\":null}";
        Map<?, ?> parsed = (Map<?, ?>) Json.parse(text);
        Map<?, ?> edit = (Map<?, ?>) ((List<?>) parsed.get("edits")).getFirst();
        assertEquals("=SUM(A1:A3) & \"é\"", edit.get("raw"));
        assertEquals(-150.0, parsed.get("n"));
        assertEquals(false, parsed.get("ok"));
        assertEquals(Arrays.asList(1.0, 2.0), Json.parse(" [ 1 , 2 ] "));
    }

    @Test
    void rejectsMalformedInput() {
        for (String bad : List.of("", "{", "[1,]", "{\"a\" 1}", "nul", "\"open", "{} extra", "[" .repeat(100))) {
            assertThrows(IllegalArgumentException.class, () -> Json.parse(bad), bad);
        }
    }

    @Test
    void storeFormatRoundTrips() {
        Map<CellAddress, String> cells = Map.of(
                CellAddress.parse("B2"), "=A1*2",
                CellAddress.parse("A1"), "line \"one\"");
        String encoded = SheetStore.encode(cells);
        assertEquals("""
                {
                  "format": "cellar/1",
                  "cells": {
                    "A1": "line \\"one\\"",
                    "B2": "=A1*2"
                  }
                }
                """, encoded);
        assertEquals(cells, SheetStore.decode(encoded));
    }

    @Test
    void sampleSheetLoads() {
        Map<CellAddress, String> sample = SheetStore.sample();
        assertEquals("Coffee cart — week 48", sample.get(CellAddress.parse("A1")));
        cellar.engine.Sheet sheet = new cellar.engine.Sheet();
        sheet.load(sample);
        assertEquals("Up 2794 this week", sheet.value("B19").display());
        assertEquals("Sat", sheet.value("B17").display());
        assertEquals("87.3", sheet.value("E14").display());
    }
}
