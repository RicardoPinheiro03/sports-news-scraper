-- Removes one article from everywhere. It looks in every club feed, not only in those of
-- the card, because the card can be missing.
-- ARGV: key prefix, id, member, pattern of the club feeds
redis.call('DEL', ARGV[1] .. 'article:' .. ARGV[2])
redis.call('ZREM', ARGV[1] .. 'feed', ARGV[3])
for _, feed in ipairs(redis.call('KEYS', ARGV[4])) do
  redis.call('ZREM', feed, ARGV[3])
end
return 1
