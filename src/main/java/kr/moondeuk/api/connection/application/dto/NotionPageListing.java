package kr.moondeuk.api.connection.application.dto;

import kr.moondeuk.api.connection.domain.NotionPage;
import kr.moondeuk.api.connection.domain.SyncStatus;
import org.springframework.data.domain.Page;

import java.time.Instant;

public record NotionPageListing(SyncStatus syncStatus, Instant lastSyncedAt, Page<NotionPage> pages) {
}
