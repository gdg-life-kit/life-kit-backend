const assert = require('node:assert/strict');
const { test } = require('node:test');
const { migrate } = require('./migrate-test-sql.cjs');

const resources = new Map([
    ['/accesslog/references.sql', 'CREATE TABLE delegations (id BIGINT);'],
    ['/start/schema.sql', 'CREATE TABLE handovers (id BIGINT);'],
    ['/start/data.sql', 'DELETE FROM handovers;'],
    ['/db/migration/V17__create_access_logs.sql', 'CREATE TABLE access_logs (id BIGINT);'],
    ['/db/migration/V15__create_notification_settings.sql', 'CREATE TABLE notification_settings (id BIGINT);'],
]);
const url = 'jdbc:tc:mysql:8.4:///fixture';
const testClass = [
    '@SpringBootTest(properties = {',
    '        "spring.datasource.url=' + url + '"',
    '})',
    '@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS,',
    '     scripts = {"/history/references.sql", "/history/create_access_logs.sql"})',
].join('\n');

test('공용 DB와 전체 마이그레이션 테스트는 변경하지 않는다', () => {
    const shared = testClass.replace(url, 'jdbc:mysql://localhost/life_kit_test');
    assert.equal(migrate(shared, resources), shared);
    const full = testClass.replace('/history/references.sql', '/start/data.sql');
    assert.equal(migrate(full, resources), full);
});

test('부분 스키마만 V4에서 멈추고 실제 V17과 참조 SQL을 재사용한다', () => {
    const result = migrate(testClass, resources);
    assert.match(result, /"spring.flyway.target=4",/);
    assert.ok(result.includes('"/accesslog/references.sql", "/db/migration/V17__create_access_logs.sql"'));
    assert.equal(migrate(result, resources), result);
});

test('동적 데이터 소스와 기존 줄바꿈 및 데이터 초기화 순서를 보존한다', () => {
    const source = [
        '@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/start-rate/schema.sql")',
        '@Sql("/start-rate/data.sql")',
        '        properties.add("spring.datasource.url", () -> "' + url + '");',
    ].join('\r\n');
    const result = migrate(source, resources);
    assert.ok(result.includes('"/start/schema.sql")\r\n@Sql("/start/data.sql")'));
    assert.ok(result.endsWith('properties.add("spring.flyway.target", () -> "4");\r\n' + source.split('\r\n').at(-1)));
    assert.equal(migrate(result, resources), result);
});

test('선택적 알림 SQL은 파일 시스템 대신 클래스패스에서 읽는다', () => {
    const source = testClass + '\nstatic final FileSystemResource SETTINGS = '
        + 'new FileSystemResource("db/pending/create_notification_settings.sql");';
    const result = migrate(source, resources);
    assert.ok(result.includes('ClassPathResource SETTINGS = new ClassPathResource("db/migration/V15__create_notification_settings.sql")'));
    assert.equal(migrate(result, resources), result);
});

test('참조 SQL이나 정식 마이그레이션이 빠지면 이관을 거부한다', () => {
    assert.throws(() => migrate(testClass, new Map()), /Missing reference SQL/);
    const partial = new Map(resources);
    partial.delete('/db/migration/V17__create_access_logs.sql');
    assert.throws(() => migrate(testClass, partial), /Missing SQL/);
});

test('V12~V17 참조가 저장소에 있는 정식 마이그레이션과 일치한다', () => {
    const fs = require('node:fs');
    const path = require('node:path');
    const directory = path.join(__dirname, '../src/main/resources/db/migration');
    const files = fs.readdirSync(directory).filter(file => /^V1[2-7]__/.test(file));
    assert.equal(files.length, 6);
    const actual = new Map([['/accesslog/references.sql', 'CREATE TABLE delegations (id BIGINT);']]);
    for (const file of files) actual.set('/db/migration/' + file, fs.readFileSync(path.join(directory, file), 'utf8'));
    for (const file of files) {
        const legacy = 'file:db/pending/' + file.split('__')[1];
        const source = testClass.replace('/history/create_access_logs.sql', legacy);
        assert.ok(migrate(source, actual).includes('"/db/migration/' + file + '"'));
    }
});
