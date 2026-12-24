-- Saves one article and its place in the feeds.
-- ARGV: key prefix, id, member (id with 19 digits), score, card (JSON), feed size, club feed
-- size, clubs...
-- Returns 1 when the article was in a feed with a higher score, and otherwise 0.
-- Redis is one instance, so the script may use keys that are not in KEYS.
local prefix, id, member, score, card = ARGV[1], ARGV[2], ARGV[3], ARGV[4], ARGV[5]
local feed_size, club_size = tonumber(ARGV[6]), tonumber(ARGV[7])
local main = prefix .. 'feed'
local function club_feed(club) return prefix .. 'feed:club:' .. club end
local function article(name) return prefix .. 'article:' .. name end

-- The clubs in a saved card. None when the card is missing or broken.
local function clubs_of(name)
  local saved = redis.call('GET', article(name))
  if not saved then return {} end
  local ok, value = pcall(cjson.decode, saved)
  if ok and type(value) == 'table' and type(value.clubs) == 'table' then return value.clubs end
  return {}
end

local old_clubs = clubs_of(id)
redis.call('SET', article(id), card)

local feeds, is_new = {{main, feed_size}}, {}
for i = 8, #ARGV do
  is_new[ARGV[i]] = true
  feeds[#feeds + 1] = {club_feed(ARGV[i]), club_size}
end
for _, club in ipairs(old_clubs) do
  if not is_new[club] then redis.call('ZREM', club_feed(club), member) end
end

-- An article has the same score in all its feeds, but it can be only in some of them.
local moved_down = 0
local function check_place(feed)
  local old = redis.call('ZSCORE', feed, member)
  if old and tonumber(old) > tonumber(score) then moved_down = 1 end
end
check_place(main)
for i = 8, #ARGV do check_place(club_feed(ARGV[i])) end

local dropped = {}
for _, feed in ipairs(feeds) do
  redis.call('ZADD', feed[1], score, member)
  for _, old in ipairs(redis.call('ZREVRANGE', feed[1], feed[2], -1)) do
    redis.call('ZREM', feed[1], old)
    dropped[old] = true
  end
end

-- Delete the card of an article that is in no feed any more.
for old in pairs(dropped) do
  local name = string.gsub(old, '^0+', '')
  local used = redis.call('ZSCORE', main, old)
  if not used then
    for _, club in ipairs(clubs_of(name)) do
      used = used or redis.call('ZSCORE', club_feed(club), old)
    end
  end
  if not used then redis.call('DEL', article(name)) end
end
return moved_down
