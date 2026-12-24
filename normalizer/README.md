# Normalizer

The normalizer gets one newspaper article, as a raw title and the raw HTML of the article part. It gives back the same words, in the same order, as plain text parts: paragraph, subheading, quote and list.

It removes only what is not part of the article, such as ads. It never rewrites, shortens or guesses text. It keeps nothing: no database and no files.

## Run and test

You need Java 21 and [sbt](https://www.scala-sbt.org). Run these in the `normalizer/` folder.

```bash
sbt test          # all tests
sbt scalafmtAll   # format the code
sbt run           # start the server, stop it with Ctrl+C
```

Try it with one local file, without a server. The parts are printed on the screen.

```bash
sbt 'run clean record "Vitória em casa" /tmp/article.html'
```

With Docker, run these in the root of the repo, because the build also needs `contracts/`.

```bash
docker build -f normalizer/Dockerfile -t normalizer .
docker run --memory 512m -p 127.0.0.1:50051:50051 --name normalizer normalizer
docker stop --timeout 30 normalizer
```

Give it 30 seconds to stop. Docker's normal 10 seconds can be too short for the calls that are still running. In Docker Compose, this is `stop_grace_period: 30s`.

The connection has no encryption and no sign-in. Keep the port inside the private network, and never open it to the internet.

## Settings

| Environment variable | Default | Meaning |
|---|---|---|
| `NORMALIZER_PORT` | `50051` | The gRPC port, from 1 to 65535 |

A wrong value stops the app at the start, with a clear error.

## Answers

| gRPC code | Meaning | Try again? |
|---|---|---|
| `OK` | The clean title and parts. A premium article has only a title. | |
| `INVALID_ARGUMENT` | The title is empty, or longer than 1,000 characters, or the content is longer than 1,000,000 characters has more than 5,000 HTML tags, or has formatting tags with too many or too long attributes (see Limits) | No |
| `FAILED_PRECONDITION` | No text was left in the content. The page layout has probably changed. | No, check the website first |
| `RESOURCE_EXHAUSTED` | The message is larger than 4 MB | No |
| `INTERNAL` | A bug in the normalizer. The log shows where. | Yes, a few times |

When `is_premium` is not set, an article without content is fine and gives only the title.

The server also has the standard health service, `grpc.health.v1.Health`. The command `health` asks it, and Docker runs that command every 30 seconds.

## Limits

| Limit | Value | Why |
|---|---|---|
| Title | 1,000 characters | No real title is longer |
| Content | 1,000,000 characters | Time and memory |
| HTML tags in the content | 5,000 | Time and memory |
| The 12 largest formatting tags together | 10,000 points | The HTML reader copies up to 12 open formatting tags, with all their attributes, into each new paragraph. So a small article can need much memory and time. |
| Articles with more than 500 tags | 3 at the same time | The others wait for their turn, and a small article can still be cleaned |
| Articles in progress | 1 for each CPU, at most 4 | Each one needs memory |

The normalizer counts each `<` as a tag, so an opening and a closing tag are two. A real article has a few hundred, and a long live blog can have a few thousand.

Formatting tags are `a`, `b`, `big`, `code`, `em`, `font`, `i`, `nobr`, `s`, `small`, `strike`, `strong`, `tt` and `u`. Each attribute gives 30 points, each of its characters 1 point, and each space in its value 30 points. In a `style`, spaces give only 1 point. In a `href`, nothing but the 30 points counts, because we never read it. So `<strong style="font-size: 12pt">` has 53 points, and text from Word or a long tracked link is no problem. Other tags, such as images, have no points.

`FormattingTags` counts in the raw HTML, before the HTML reader uses any memory. It can count too much, for example for a tag in a comment, but never too little. This limit is for every article, because 8 hostile ones with only 1,000 tags also took about 30 seconds.

The content of a premium article is never read, so its tags are not counted.

The numbers were measured with 4 CPUs and the memory of a container of 512 MB: 8 of the worst articles that we know, sent at the same time, were all cleaned in less than 6 seconds. For 8 live blogs of 5,000 tags it was less than 2 seconds. Java gets half of the memory for its objects. The rest is for Java itself, the network and the health check, which is a second small Java. Measure again before you raise a limit or give the container less memory.

## Log

There is one line for each article. It never has a title or article text.

```text
website=record code=OK parts=12 warnings= ms=8
```

A message that is too large never reaches our code. For that, gRPC writes its own warning.

## Design

| File | Job |
|---|---|
| `TextCleaner` | Cleans one line of text |
| `ContentCleaner` | Turns the HTML into clean parts |
| `Normalizer` | The rules: size limits, premium articles, empty articles |
| `FormattingTags` | Finds formatting tags that would need too much memory |
| `server/Contract` | The only file that knows the code generated from `contracts/` |
| `server/NormalizerServer` | The gRPC server: threads, errors, health and stopping |
| `server/Commands` | The commands `health` and `clean` |

- The normalizer uses one cleaning thread for each CPU, but at most 4. Health checks have their own threads, so they are answered when all cleaners are busy.
- When it is asked to stop, it takes no new calls and gives the running ones up to 20 seconds.
