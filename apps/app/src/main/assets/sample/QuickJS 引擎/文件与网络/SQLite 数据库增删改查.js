"quickjs";
// 用内存数据库演示 Android SQLite 的增删改查与事务。
const SQLiteDatabase = Java.type('android.database.sqlite.SQLiteDatabase');
const ContentValues = Java.type('android.content.ContentValues');
const db = SQLiteDatabase.create(null);

function insertStudent(name, age, score) {
    const values = new ContentValues();
    values.put('name', name);
    values.put('age', age);
    if (score !== undefined) values.put('score', score);
    const rowId = db.insert('STUDENT', null, values);
    if (rowId < 0) throw new Error('插入失败：' + name);
}

function students() {
    const cursor = db.rawQuery('SELECT name, age, score FROM STUDENT ORDER BY id', null);
    const rows = [];
    try {
        while (cursor.moveToNext()) {
            rows.push({
                name: String(cursor.getString(0)),
                age: cursor.getInt(1),
                score: cursor.isNull(2) ? null : cursor.getInt(2)
            });
        }
        return rows;
    } finally {
        cursor.close();
    }
}

try {
    db.execSQL('CREATE TABLE STUDENT(id INTEGER PRIMARY KEY, name TEXT NOT NULL, age INTEGER NOT NULL, score INTEGER)');
    insertStudent('张三', 18, 90);
    insertStudent('李四', 19, 60);
    insertStudent('王五', 20);
    console.log('初始数据', students());

    const values = new ContentValues();
    values.put('score', 70);
    if (db.update('STUDENT', values, 'name = ?', ['李四']) !== 1) throw new Error('更新行数不符');
    db.beginTransaction();
    try {
        values.put('score', 100);
        db.update('STUDENT', values, 'age = ?', ['19']);
        db.delete('STUDENT', 'age = ?', ['20']);
        db.setTransactionSuccessful();
    } finally {
        db.endTransaction();
    }

    db.delete('STUDENT', 'age = ?', ['18']);
    const result = students();
    if (result.length !== 1 || result[0].name !== '李四' || result[0].score !== 100) {
        throw new Error('事务结果不符：' + JSON.stringify(result));
    }
    console.log('QUICKJS_SQLITE_SAMPLE_OK', result);
} finally {
    db.close();
}
