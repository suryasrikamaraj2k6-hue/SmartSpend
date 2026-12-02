# SmartSpend – Personal Finance and Savings Management

A Java web application starter implementing the core features in the project presentation:
- Record income and expenses, categories, payment methods, dates, edit/delete
- Monthly category budgets and overspending indicators
- Savings goals and progress
- Dashboard totals and monthly category report

## Technology
Java 17+, Maven, Jakarta Servlet 6 (Tomcat 10.1+), MySQL 8+, JDBC, HTML/CSS/JavaScript.

## 1. Create the database
1. Open MySQL Workbench.
2. Open and execute `database/schema.sql`.
3. The script creates the `smartspend` database and required tables.

## 2. Configure database credentials
Set environment variables before starting VS Code, or edit `src/main/java/com/smartspend/util/DB.java`.
- `SMARTSPEND_DB_URL` (default: `jdbc:mysql://localhost:3306/smartspend?useSSL=false&serverTimezone=UTC`)
- `SMARTSPEND_DB_USER` (default: `root`)
- `SMARTSPEND_DB_PASSWORD` (default: empty)

Windows PowerShell example (for the current terminal only):
```powershell
$env:SMARTSPEND_DB_USER="root"
$env:SMARTSPEND_DB_PASSWORD="YOUR_MYSQL_PASSWORD"
```

## 3. Build
Open this folder in VS Code. Ensure JDK 17+ and Maven are installed.
```powershell
mvn clean package
```
This creates `target/SmartSpend.war`.

## 4. Run on Tomcat
1. Install Apache Tomcat 10.1.
2. Copy `target/SmartSpend.war` into Tomcat's `webapps` folder.
3. Start Tomcat (`bin\startup.bat` on Windows).
4. Open `http://localhost:8080/SmartSpend/`.

## 5. First use
The dashboard opens with zero totals. Add an income/expense transaction, set a budget, or create a savings goal.
All data is stored in MySQL. This starter is a single-user local academic project; authentication and multi-user security are not included.

## Project structure
```text
SmartSpend/
├── database/schema.sql
├── src/main/java/com/smartspend/
│   ├── servlet/ApiServlet.java
│   └── util/DB.java
├── src/main/webapp/
│   ├── index.html
│   ├── css/style.css
│   └── js/app.js
└── pom.xml
```

## Troubleshooting
- `mvn is not recognized`: install Maven and add its `bin` folder to PATH, or use VS Code's Maven extension.
- `Access denied for user`: update the MySQL username/password environment variables.
- `Communications link failure`: start MySQL Server and confirm port 3306.
- Tomcat 9 is not compatible with this Jakarta Servlet 6 project; use Tomcat 10.1+.
