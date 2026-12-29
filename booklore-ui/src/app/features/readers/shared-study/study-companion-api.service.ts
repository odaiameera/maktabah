import {inject, Injectable} from '@angular/core';
import {HttpClient} from '@angular/common/http';
import {Observable} from 'rxjs';
import {API_CONFIG} from '../../../core/config/api-config';
import {UnifiedSearchResponse} from '../../../shared/service/unified-search.service';

export type StudyActionType = 'EXPLAIN' | 'TRANSLATE' | 'SUMMARIZE' | 'FLASHCARDS';

export interface StudyCapabilitiesResponse {
  relatedPassagesAvailable: boolean;
  aiTutorAvailable: boolean;
  activeChatModel?: string;
  availableChatModels: string[];
  hintMessage?: string;
}

export interface RelatedPassagesRequest {
  currentBookId: number;
  text: string;
  limit?: number;
}

export interface StudyExplainRequest {
  bookId: number;
  action: StudyActionType;
  selectedText: string;
  chapterTitle?: string;
  targetLanguage?: string;
  preferredModel?: string;
}

export interface StudyExplainResponse {
  action: StudyActionType;
  model: string;
  markdownContent: string;
  processingTimeMs: number;
}

@Injectable({
  providedIn: 'root'
})
export class StudyCompanionApiService {
  private readonly baseUrl = `${API_CONFIG.BASE_URL}/api/v1/study`;
  private readonly http = inject(HttpClient);

  getCapabilities(): Observable<StudyCapabilitiesResponse> {
    return this.http.get<StudyCapabilitiesResponse>(`${this.baseUrl}/capabilities`);
  }

  findRelatedPassages(request: RelatedPassagesRequest): Observable<UnifiedSearchResponse> {
    return this.http.post<UnifiedSearchResponse>(`${this.baseUrl}/related-passages`, request);
  }

  runStudyAction(request: StudyExplainRequest): Observable<StudyExplainResponse> {
    return this.http.post<StudyExplainResponse>(`${this.baseUrl}/explain`, request);
  }

  exportMarkdown(bookId: number): Observable<Blob> {
    return this.http.get(`${this.baseUrl}/books/${bookId}/export.md`, {
      responseType: 'blob'
    });
  }
}
