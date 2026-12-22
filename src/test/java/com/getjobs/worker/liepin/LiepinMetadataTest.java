package com.getjobs.worker.liepin;

import com.getjobs.application.entity.LiepinEntity;
import com.getjobs.application.service.LiepinService;
import com.getjobs.application.service.ResumeMatchService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.*;

class LiepinMetadataTest {
    @Test
    void excludedPostingNeverReachesMetadataOrSnapshotBatch() {
        var pool = mock(ResumeMatchService.class);
        when(pool.excludedPostingIds("liepin")).thenReturn(java.util.Set.of("124"));
        var raw = mock(LiepinService.class);
        var worker = new Liepin();
        ReflectionTestUtils.setField(worker, "resumeMatchService", pool);
        ReflectionTestUtils.setField(worker, "liepinService", raw);
        ReflectionTestUtils.invokeMethod(worker, "parseAndPersistLiepinData", """
                {"data":{"jobCardList":[{"job":{"jobId":124,"title":"排除岗"}},
                    {"job":{"jobId":125,"title":"保留岗"}}]}}
                """);
        verify(raw).insertSnapshotsIfNotExistsBatch(argThat(rows -> rows.size() == 1
                && rows.getFirst().getJobId() == 125L && "保留岗".equals(rows.getFirst().getJobTitle())));
    }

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
