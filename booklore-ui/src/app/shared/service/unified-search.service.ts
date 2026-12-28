import {inject, Injectable} from '@angular/core';
import {HttpClient, HttpParams} from '@angular/common/http';
import {Observable} from 'rxjs';
import {API_CONFIG} from '../../core/config/api-config';

export type SearchMode = 'LEXICAL' | 'HYBRID';

export interface UnifiedSearchRequest {
  query: string;
  mode?: SearchMode;
  bookId?: number;
  bookFileId?: number;
  libraryIds?: number[];
  bookTypes?: string[];
  language?: string;
  limit?: number;
  includeBooks?: boolean;
  includePassages?: boolean;
  includeNotes?: boolean;
}

export interface BookSearchHit {
  bookId: number;
  libraryId: number;
  title: string;
  highlightedTitle: string;
  subtitle?: string;
  seriesName?: string;
  seriesNumber?: number;
  authors: string[];
  categories: string[];
  bookTypes: string[];
  publishedYear?: number;
  language?: string;
  coverUpdatedOn?: string;
  highlightedDescription?: string;
}

export interface PassageSearchHit {
  id: string;
  bookId: number;
  bookFileId?: number;
  libraryId: number;
  bookType: string;
  primaryFormat: boolean;
  bookTitle: string;
  authors: string[];
  coverUpdatedOn?: string;
  chapterTitle?: string;
  pageNumber?: number;
  spineIndex?: number;
  spineHref?: string;
  snippetAnchor?: string;
  highlightedSnippet: string;
  deepLink: string;
}

export interface NoteSearchHit {
  id: string;
  sourceType: string;
  sourceEntityId?: number;
  bookId: number;
  libraryId: number;
  bookTitle: string;
  primaryBookType?: string;
  coverUpdatedOn?: string;
  chapterTitle?: string;
  cfi?: string;
  pageNumber?: number;
  color?: string;
  highlightedNote?: string;
  highlightedSelectedText?: string;
  deepLink: string;
}

export interface UnifiedSearchResponse {
  query: string;
  effectiveMode: SearchMode;
  searchEnabled: boolean;
  meilisearchAvailable: boolean;
  hybridAvailable: boolean;
  processingTimeMs: number;
  books: BookSearchHit[];
  passages: PassageSearchHit[];
  notes: NoteSearchHit[];
}

export interface SearchAdminStatusResponse {
  searchEnabled: boolean;
  workerEnabled: boolean;
  hybridEnabled: boolean;
  meilisearchHealthy: boolean;
  ollamaReachable: boolean;
  ollamaModelInstalled: boolean;
  ollamaModel: string;
  ollamaMessage: string;
  vectorDimensions: number;
  indexedBooksCount: number;
  indexedPassagesCount: number;
  indexedNotesCount: number;
  booksPendingLexical: number;
  booksPendingVector: number;
  booksReady: number;
  booksFailed: number;
  filesPendingLexical: number;
  filesPendingVector: number;
  filesReady: number;
  filesSkippedScannedPdf: number;
  filesFailed: number;
  outboxPending: number;
  outboxFailed: number;
}

@Injectable({
  providedIn: 'root'
})
export class UnifiedSearchService {
  private readonly baseUrl = `${API_CONFIG.BASE_URL}/api/v1/search`;
  private readonly http = inject(HttpClient);

  search(request: UnifiedSearchRequest): Observable<UnifiedSearchResponse> {
    return this.http.post<UnifiedSearchResponse>(this.baseUrl, request);
  }

  searchInsideBook(bookId: number, query: string, fileId?: number, mode: SearchMode = 'LEXICAL', limit = 25): Observable<UnifiedSearchResponse> {
    let params = new HttpParams()
      .set('q', query)
      .set('mode', mode)
      .set('limit', String(limit));
    if (fileId != null) {
      params = params.set('fileId', String(fileId));
    }
    return this.http.get<UnifiedSearchResponse>(`${this.baseUrl}/books/${bookId}`, {params});
  }

  getAdminStatus(): Observable<SearchAdminStatusResponse> {
    return this.http.get<SearchAdminStatusResponse>(`${this.baseUrl}/admin/status`);
  }

  triggerReindex(full = false): Observable<{queuedItems: number; fullReindex: boolean}> {
    return this.http.post<{queuedItems: number; fullReindex: boolean}>(`${this.baseUrl}/admin/reindex?full=${full}`, {});
  }
}
