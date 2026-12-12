package com.getjobs.worker.liepin;

import com.getjobs.application.entity.LiepinEntity;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class LiepinMetadataTest {
    @Test
    void matchesOnlyUniqueJobIdsRegardlessOfCardOrder() {
        var sh = new LiepinEntity();
        sh.setJobId(124L);
        sh.setJobArea("上海");
        var bj = new LiepinEntity();
        bj.setJobId(125L);
        bj.setJobArea("北京");
        assertSame(bj, Liepin.metadataFor(List.of(sh, bj), 125L));
        assertSame(bj, Liepin.metadataFor(List.of(bj, sh), 125L));
        assertNull(Liepin.metadataFor(List.of(sh), null));
        assertNull(Liepin.metadataFor(List.of(sh), 125L));
        assertNull(Liepin.metadataFor(List.of(sh, sh), 124L));
    }
}
