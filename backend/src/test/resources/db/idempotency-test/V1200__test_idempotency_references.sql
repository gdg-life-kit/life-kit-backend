-- 회원 테스트의 Hibernate 검증에 필요한 #21 외래 키 대상만 일회용 DB에 준비한다.
CREATE TABLE handovers (id BIGINT PRIMARY KEY);
CREATE TABLE task_progress_logs (id BIGINT PRIMARY KEY);
