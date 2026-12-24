import { describe, expect, it } from 'vitest';
import { createFeedMemory } from './feedMemory';
import { article, NOW } from './test/articles';

const news = { articles: [article()], nextCursor: 'next', at: NOW };
const place = { articleId: 1, scrollY: 300 };

describe('createFeedMemory', () => {
  it('gives the news and the place back, more than once', () => {
    const memory = createFeedMemory();
    memory.keepNews('/', news);
    memory.keepPlace('/', place);
    expect(memory.recall('/')).toEqual({ feed: '/', news, place });
    expect(memory.recall('/')).toEqual({ feed: '/', news, place });
  });

  it('keeps only the last feed, without the place of the one before', () => {
    const memory = createFeedMemory();
    memory.keepNews('/', news);
    memory.keepPlace('/', place);
    expect(memory.recall('/?clube=porto')).toBeNull();
    memory.keepNews('/?clube=porto', news);
    expect(memory.recall('/')).toBeNull();
    expect(memory.recall('/?clube=porto')?.place).toBeNull();
  });

  it('keeps no place without news of the same feed', () => {
    const memory = createFeedMemory();
    memory.keepPlace('/', place);
    expect(memory.recall('/')).toBeNull();
    memory.keepNews('/', news);
    memory.keepPlace('/?clube=porto', place);
    expect(memory.recall('/')?.place).toBeNull();
  });

  it('forgets everything', () => {
    const memory = createFeedMemory();
    memory.keepNews('/', news);
    memory.forgetNews();
    expect(memory.recall('/')).toBeNull();
  });
});
