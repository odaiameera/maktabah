import {HttpClient, provideHttpClient} from '@angular/common/http';
import {HttpTestingController, provideHttpClientTesting} from '@angular/common/http/testing';
import {TestBed} from '@angular/core/testing';
import {afterEach, beforeEach, describe, expect, it} from 'vitest';
import {PdfListeningPosition} from './pdf-listening-position';

const mark = {page: 11, paragraph: 0, part: 0, fingerprint: 'ff004411', finished: false};

describe('PDF listening position', () => {
  let requests: HttpTestingController;
  let client: HttpClient;
  const open = (user = 1, file = 42) => new PdfListeningPosition(client, user, 9, file);
  const url = (req: {url: string}) => req.url.endsWith('/study/books/9/files/42/listening-position');
  beforeEach(() => {
    TestBed.configureTestingModule({providers: [provideHttpClient(), provideHttpClientTesting()]});
    requests = TestBed.inject(HttpTestingController);
    client = TestBed.inject(HttpClient);
  });
  afterEach(() => {
    requests.verify();
    localStorage.clear();
  });

  it('saves locally immediately and serialises cross-device updates with revisions', () => {
    const pos = open();
    requests.expectOne(url).flush(null);
    pos.save(mark);
    const one = requests.expectOne(url);
    expect(one.request.method).toBe('PUT');
    expect(one.request.body).toEqual({...mark, revision: 0});
    pos.save({...mark, paragraph: 1});
    pos.save({...mark, page: 12});
    requests.expectNone(url);
    one.flush(null);
    const two = requests.expectOne(url);
    expect(two.request.body).toEqual({...mark, page: 12, revision: 1});
    two.flush(null);
    expect(open().saved()?.page).toBe(12);
    requests.expectOne(url).flush({...mark, page: 13, revision: 3});
    expect(open(2).saved()).toBeNull();
    requests.expectOne(url).flush(null);
    expect(open(1, 41).saved()).toBeNull();
    requests.expectOne(req => req.url.endsWith('/41/listening-position')).flush(null);
  });

  it('restores another device’s checkpoint and does not retry an old tab over a newer save', () => {
    const pos = open();
    requests.expectOne(url).flush({...mark, page: 12, revision: 8});
    expect(pos.saved()?.page).toBe(12);
    pos.save(mark);
    requests.expectOne(url).flush(null, {status: 409, statusText: 'Conflict'});
    expect(pos.warning()).toContain('another device');
    pos.save({...mark, paragraph: 1});
    requests.expectNone(url);
  });

  it('keeps unsynced places on reload and ignores invalid remote bookmarks', () => {
    const pos = open();
    requests.expectOne(url).flush(null);
    pos.save(mark);
    requests.expectOne(url).flush(null, {status: 503, statusText: 'Offline'});
    const again = open();
    expect(again.saved()).toMatchObject(mark);
    requests.expectOne(url).flush({...mark, page: -1, revision: 7});
    expect(again.saved()).toMatchObject(mark);
  });

  it('does not drop the first audible position if server history arrives after play', () => {
    const pos = open();
    const read = requests.expectOne(url);
    pos.save(mark);
    read.flush({...mark, page: 8, revision: 3});
    expect(pos.saved()?.page).toBe(11);
    const write = requests.expectOne(url);
    expect(write.request.body).toEqual({...mark, revision: 3});
    write.flush(null);
  });

  it('retains the next mark when a timed-out write was committed on the server', () => {
    const pos = open();
    requests.expectOne(url).flush(null);
    pos.save(mark);
    requests.expectOne(url).error(new ProgressEvent('timeout'));
    pos.save({...mark, page: 12});
    requests.expectOne(url).flush(null, {status: 409, statusText: 'Conflict'});
    const check = requests.expectOne(url);
    expect(check.request.method).toBe('GET');
    check.flush({...mark, revision: 1});
    const latest = requests.expectOne(url);
    expect(latest.request.body).toEqual({...mark, page: 12, revision: 1});
    latest.flush(null);
    expect(pos.warning()).toBe('');
  });

  it('recognises the second of two uncertain writes before saving the next paragraph', () => {
    const pos = open();
    requests.expectOne(url).flush(null);
    pos.save(mark);
    requests.expectOne(url).error(new ProgressEvent('timeout'));
    pos.save({...mark, page: 12});
    requests.expectOne(url).error(new ProgressEvent('timeout'));
    pos.save({...mark, page: 13});
    requests.expectOne(url).flush(null, {status: 409, statusText: 'Conflict'});
    requests.expectOne(url).flush({...mark, page: 12, revision: 1});
    const latest = requests.expectOne(url);
    expect(latest.request.body).toEqual({...mark, page: 13, revision: 1});
    latest.flush(null);
    expect(pos.warning()).toBe('');
  });

  it('pins browser requests to the viewer and cancels pending requests on detach', () => {
    const pos = open();
    const read = requests.expectOne(url);
    expect(read.request.params.get('viewer')).toBe('1');
    read.flush(null);
    pos.save(mark);
    const write = requests.expectOne(url);
    expect(write.request.params.get('viewer')).toBe('1');
    pos.save({...mark, page: 12});
    pos.detach();
    expect(write.cancelled).toBe(true);
    pos.flush();
    pos.save(mark);
    requests.expectNone(url);
    const other = open(2);
    const get = requests.expectOne(url);
    other.detach();
    expect(get.cancelled).toBe(true);
  });

  it('recovers a queued position if an earlier PUT committed as this tab closed', () => {
    const pos = open();
    requests.expectOne(url).flush(null);
    pos.save(mark);
    requests.expectOne(url);
    pos.save({...mark, page: 12});
    pos.detach();
    const again = open();
    requests.expectOne(url).flush({...mark, revision: 1});
    expect(again.saved()?.page).toBe(12);
    const write = requests.expectOne(url);
    expect(write.request.body).toEqual({...mark, page: 12, revision: 1});
    write.flush(null);
  });

  it('resolves a late commit after reload without discarding the more recent queued mark', () => {
    const pos = open();
    requests.expectOne(url).flush(null);
    pos.save(mark);
    requests.expectOne(url);
    pos.save({...mark, page: 12});
    pos.detach();
    const again = open();
    requests.expectOne(url).flush(null);
    const rebased = requests.expectOne(url);
    expect(rebased.request.body.page).toBe(12);
    rebased.flush(null, {status: 409, statusText: 'Conflict'});
    const read = requests.expectOne(url);
    expect(read.request.method).toBe('GET');
    expect(read.request.params.get('viewer')).toBe('1');
    read.flush({...mark, revision: 1});
    const resumed = requests.expectOne(url);
    expect(resumed.request.body).toEqual({...mark, page: 12, revision: 1});
    resumed.flush(null);
    expect(again.saved()?.page).toBe(12);
  });

  it('syncs a new mark queued while the previous tab’s identical PUT is retried', () => {
    const first = open();
    requests.expectOne(url).flush(null);
    first.save(mark);
    requests.expectOne(url);
    first.detach();
    const second = open();
    requests.expectOne(url).flush(null);
    const retry = requests.expectOne(url);
    expect(retry.request.body).toEqual({...mark, revision: 0});
    second.save({...mark, paragraph: 1});
    retry.flush(null, {status: 409, statusText: 'Conflict'});
    const verify = requests.expectOne(url);
    expect(verify.request.method).toBe('GET');
    verify.flush({...mark, revision: 1});
    const newer = requests.expectOne(url);
    expect(newer.request.body).toEqual({...mark, paragraph: 1, revision: 1});
    newer.flush(null);
    expect(second.warning()).toBe('');
  });
});
