package com.checker.service;

import com.checker.manager.collection.PixivCollectionManager;
import com.checker.manager.komga.PixivKomgaManager;
import com.checker.manager.novel.PixivNovelManager;
import com.checker.model.dataobject.PixivCollection;
import com.checker.model.dataobject.PixivNovel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.io.IOException;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class PixivCollectionServiceTest {
    @Test
    void rejectsExistingMembershipBeforeChangingKomga() {
        PixivCollectionManager collections = mock(PixivCollectionManager.class);
        PixivNovelManager novels = mock(PixivNovelManager.class);
        PixivKomgaManager komga = mock(PixivKomgaManager.class);
        PixivNovelLinks links = mock(PixivNovelLinks.class);
        PixivCollection collection = new PixivCollection();
        collection.setName("New collection");
        when(collections.get(2)).thenReturn(collection);
        when(collections.memberships(List.of(42L))).thenReturn(Map.of(42L, List.of("Existing collection")));

        PixivCollectionService service = new PixivCollectionService(collections, novels, komga, "library", links);
        assertThrows(IllegalArgumentException.class, () -> service.addBooks(2, List.of(42L)));

        verifyNoInteractions(novels, komga);
        verify(collections, never()).addExisting(anyLong(), any(PixivNovel.class), anyString());
    }

    @Test
    void secondBookLookupFailureWritesNeitherKomgaNorDatabase() throws Exception {
        var collections = mock(PixivCollectionManager.class);
        var novels = mock(PixivNovelManager.class);
        var komga = mock(PixivKomgaManager.class);
        var target = new PixivCollection();
        target.setName("Target");
        when(collections.get(2)).thenReturn(target);
        for (long id : List.of(42L, 43L)) {
            var novel = new PixivNovel();
            novel.setNovelId(id);
            novel.setStatus("IMPORTED");
            novel.setKomgaBookId("book" + id);
            when(novels.get(id)).thenReturn(novel);
        }
        when(komga.seriesIdForBook("book42", "library")).thenReturn("seriesA");
        when(komga.seriesIdForBook("book43", "library")).thenThrow(new IOException("offline"));
        var service = new PixivCollectionService(collections, novels, komga, "library", null);
        assertThrows(IOException.class, () -> service.moveBooks(2, List.of(42L, 43L)));
        assertThrows(IOException.class, () -> service.addBooks(2, List.of(42L, 43L)));
        verify(komga, never()).applyCollectionChanges(any(), any(), any(), any());
        verify(collections, never()).replaceMemberships(anyLong(), anyMap(), anyString(), anySet());
    }

    @Test
    void movesBooksAndKeepsOldKomgaSeriesWhenAnotherBookStillUsesIt() throws Exception {
        PixivCollectionManager collections = mock(PixivCollectionManager.class);
        PixivNovelManager novels = mock(PixivNovelManager.class);
        PixivKomgaManager komga = mock(PixivKomgaManager.class);
        PixivCollection target = new PixivCollection();
        target.setName("Target");
        PixivCollection previous = new PixivCollection();
        previous.setKomgaCollectionId("old-komga");
        when(collections.get(2)).thenReturn(target);
        when(collections.get(1)).thenReturn(previous);
        when(collections.membershipIds(List.of(42L, 43L))).thenReturn(Map.of(
                42L, List.of(1L), 43L, List.of(1L)));
        when(collections.remainingBookIds(1, List.of(42L, 43L))).thenReturn(List.of("book3"));
        for (long id : List.of(42L, 43L)) {
            PixivNovel novel = new PixivNovel();
            novel.setNovelId(id);
            novel.setStatus("IMPORTED");
            novel.setKomgaBookId("book" + (id - 41));
            when(novels.get(id)).thenReturn(novel);
        }
        when(komga.applyCollectionChanges(eq("Target"), eq(Set.of("seriesA", "seriesB")),
                eq(Map.of("old-komga", Set.of("seriesB"))), any())).thenAnswer(call -> {
            Consumer<String> commit = call.getArgument(3);
            commit.accept("target-komga");
            return "target-komga";
        });
        when(komga.seriesIdForBook("book1", "library")).thenReturn("seriesA");
        when(komga.seriesIdForBook("book2", "library")).thenReturn("seriesB");
        when(komga.seriesIdForBook("book3", "library")).thenReturn("seriesA");

        PixivCollectionService service = new PixivCollectionService(collections, novels, komga, "library", mock(PixivNovelLinks.class));
        service.moveBooks(2, List.of(42L, 43L));

        verify(komga).applyCollectionChanges(eq("Target"), eq(Set.of("seriesA", "seriesB")),
                eq(Map.of("old-komga", Set.of("seriesB"))), any());
        verify(collections).replaceMemberships(eq(2L), argThat(m -> m.size() == 2), eq("target-komga"),
                eq(java.util.Set.of(1L)));
    }
}
