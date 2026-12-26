// 정식 PR을 조합한 작업 공간에서만 사용하는 일회성 테스트 소스 이관 도구.
// 기본값은 검사 전용이다. 변경 전에 모든 리소스와 적용 대상을 확인한다.
const fs = require('node:fs');
const path = require('node:path');

const aliases = new Map([
    ['/history/references.sql', '/accesslog/references.sql'],
    ['/expiry-notification/references.sql', '/notification/references.sql'],
    ['/cors-auth/references.sql', '/link-rate/references.sql'],
    ['/progress-work/references.sql', '/link-rate/references.sql'],
    ['/preview-status/references.sql', '/link-rate/references.sql'],
]);
for (const group of ['start-rate', 'handover-keys', 'list-lifecycle', 'end-link']) {
    const source = group === 'end-link' ? 'handover-end' : 'start';
    for (const file of ['schema.sql', 'data.sql']) {
        aliases.set('/' + group + '/' + file, '/' + source + '/' + file);
    }
}

const migrations = new Map([
    ['create_task_access_tokens.sql', 12],
    ['create_sms_messages.sql', 13],
    ['create_idempotency_keys.sql', 14],
    ['create_notification_settings.sql', 15],
    ['create_notifications.sql', 16],
    ['create_access_logs.sql', 17],
]);

function resolveSql(name) {
    const file = path.posix.basename(name);
    const version = migrations.get(file);
    if (version) return '/db/migration/V' + version + '__' + file;
    return aliases.get(name) ?? name;
}

const sqlPath = /"((?:file:db\/pending\/|\/|db\/|sms\/)[\w/.-]+\.sql)"/g;
const partialSchema = /\bCREATE TABLE (?:delegations|handovers)\b/i;

function migrate(source, resources) {
    // 회원 공용 DB와 전체 스키마 검증에는 target을 지정하지 않는다.
    if (!/spring\.datasource\.url(?:=|", \(\) -> ")jdbc:tc:mysql:/.test(source)
        || !source.includes('Sql.ExecutionPhase.BEFORE_TEST_CLASS')) return source;

    const scripts = Array.from(source.matchAll(sqlPath), match => resolveSql(match[1]));
    const fixtures = scripts.filter(name => /\/(?:schema|references|sms-references|work)\.sql$/.test(name));
    for (const name of fixtures) {
        if (!resources.has(name)) throw Error('Missing reference SQL: ' + name);
    }
    if (!fixtures.some(name => partialSchema.test(resources.get(name))) && !partialSchema.test(source)) {
        return source;
    }

    // 직접 테이블을 만드는 기능 테스트만 V4까지 실행한다. V12~V17은 필요한 파일을 @Sql로 읽는다.
    for (const sql of scripts) {
        if (!resources.has(sql.startsWith('/') ? sql : '/' + sql)) throw Error('Missing SQL: ' + sql);
    }
    let text = source.replace(sqlPath, (_, name) => '"' + resolveSql(name) + '"');
    // 문자 최종 실패 알림은 @Sql 대신 ResourceDatabasePopulator에서 선택적으로 로드한다.
    if (source.includes('new FileSystemResource("db/pending/create_notification')) {
        text = text.replace(/new FileSystemResource\("(\/db\/migration\/V1[56]__\w+\.sql)"\)/g,
            (_, name) => 'new ClassPathResource("' + name.slice(1) + '")')
            .replace(/static final FileSystemResource (SETTINGS|NOTIFICATIONS) = new ClassPathResource/g,
                'static final ClassPathResource $1 = new ClassPathResource');
        if (!text.includes('new FileSystemResource(')) {
            text = text.replace(/import org\.springframework\.core\.io\.FileSystemResource;\r?\n/, '');
        }
    }
    if (text.includes('db/pending/') || text.includes('new FileSystemResource("/db/migration/')) {
        throw Error('Unresolved temporary SQL reference');
    }
    if (!text.includes('spring.flyway.target')) {
        const nl = text.includes('\r\n') ? '\r\n' : '\n';
        if (text.includes('properties.add("spring.datasource.url"')) {
            text = text.replace('properties.add("spring.datasource.url"',
                'properties.add("spring.flyway.target", () -> "4");' + nl + '        properties.add("spring.datasource.url"');
        } else {
            text = text.replace(/(@SpringBootTest\([^)]*?properties\s*=\s*\{)/,
                '$1' + nl + '        "spring.flyway.target=4",');
        }
        if (!text.includes('spring.flyway.target')) throw Error('Unsupported @SpringBootTest properties');
    }
    return text;
}

function run() {
    const args = process.argv.slice(2);
    if (args.length > 1 || (args.length && args[0] !== '--write')) throw Error('Usage: node db/migrate-test-sql.cjs [--write]');
    if (!fs.existsSync('src/main/resources/db/migration/V11__create_handover_tables.sql')) {
        throw Error('Run from backend/ with the formal handover migrations');
    }
    const files = fs.readdirSync('src', {recursive: true}).map(p => 'src/' + p.split(path.sep).join('/'));
    const resources = new Map();
    for (const file of files) {
        const match = file.match(/^src\/(?:main|test|\w+Test)\/resources(\/.*\.sql)$/);
        if (!match) continue;
        if (resources.has(match[1])) throw Error('Duplicate SQL resource: ' + match[1]);
        resources.set(match[1], fs.readFileSync(file, 'utf8'));
    }
    const changes = new Map();
    for (const file of files.filter(p => /^src\/(?:test|\w+Test)\/java\/.*Test\.java$/.test(p))) {
        const before = fs.readFileSync(file, 'utf8');
        try {
            const after = migrate(before, resources);
            if (after !== before) changes.set(file, after);
        } catch (error) {
            throw Error(file + ': ' + error.message);
        }
    }
    for (const [file, content] of changes) {
        console.log(file);
        if (args.length) fs.writeFileSync(file, content);
    }
    console.log((args.length ? 'Updated: ' : 'Pending: ') + changes.size);
    if (changes.size && !args.length) process.exitCode = 1;
}

if (require.main === module) run();
module.exports = { migrate };
