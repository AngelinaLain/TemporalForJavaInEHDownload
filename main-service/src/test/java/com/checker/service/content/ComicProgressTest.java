package com.checker.service.content;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ComicProgressTest {
    @Test void heartbeatsWhileBlockedAndStopsAtClose() throws Exception {
        var beats=new CountDownLatch(2);
        var after=new CountDownLatch(1);
        try(var p=new ComicProgress(mock(JdbcTemplate.class),7,"r",()->{
            if(beats.getCount()==0) after.countDown();
            beats.countDown();
        },20)) {
            assertTrue(beats.await(3,TimeUnit.SECONDS));
            p.close();
            long pending=after.getCount();
            Thread.sleep(80);
            assertEquals(pending,after.getCount());
        }
    }

    @Test void retryOnlyTransientFailures() {
        List<Long> waits=new ArrayList<>();
        var count=new AtomicInteger();
        String result=ComicProgress.retry(()->{},()->{
            if(count.incrementAndGet()==1) throw new HttpServerErrorException(HttpStatus.BAD_GATEWAY);
            if(count.get()==2) throw new ResourceAccessException("timeout");
            return "ok";
        },waits::add);
        assertEquals("ok",result);
        assertEquals(List.of(2000L,5000L),waits);
        for(var status:List.of(HttpStatus.SERVICE_UNAVAILABLE,HttpStatus.GATEWAY_TIMEOUT)) {
            waits.clear();
            assertThrows(HttpServerErrorException.class,()->ComicProgress.retry(()->{},()->{
                throw new HttpServerErrorException(status);
            },waits::add));
            assertEquals(2,waits.size());
        }
        assertThrows(HttpClientErrorException.class,()->ComicProgress.retry(()->{},()->{
            throw new HttpClientErrorException(HttpStatus.UNPROCESSABLE_ENTITY);
        },ms->fail("permanent error must not retry")));
    }
}
