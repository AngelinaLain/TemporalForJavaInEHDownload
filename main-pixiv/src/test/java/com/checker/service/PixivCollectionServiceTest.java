package com.checker.service;

import com.checker.manager.collection.PixivCollectionManager;
import com.checker.manager.komga.PixivKomgaManager;
import com.checker.manager.novel.PixivNovelManager;
import com.checker.model.dataobject.PixivCollection;
import com.checker.model.dataobject.PixivNovel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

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
}
