# 로컬 DB 이미지: PostGIS(공간 질의) + pgvector(의미 검색)
FROM imresamu/postgis:17-3.6.1-trixie
RUN apt-get update \
	&& apt-get install -y --no-install-recommends postgresql-17-pgvector \
	&& rm -rf /var/lib/apt/lists/*
