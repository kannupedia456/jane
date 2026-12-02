@rem
@rem Gradle startup script for Windows.
@rem
@rem NOTE: the Gradle wrapper JAR (gradle\wrapper\gradle-wrapper.jar) is a
@rem binary artifact not committed to this repository. Generate it once with
@rem `gradle wrapper` (or let Android Studio sync generate it) before using
@rem this script.
@rem

@if "%DEBUG%"=="" @echo off
setlocal

set DIRNAME=%~dp0
if "%DIRNAME%"=="" set DIRNAME=.
set APP_BASE_NAME=%~n0
set APP_HOME=%DIRNAME%

set CLASSPATH=%APP_HOME%\gradle\wrapper\gradle-wrapper.jar

if not exist "%CLASSPATH%" (
  echo ERROR: Gradle wrapper JAR not found at %CLASSPATH%
  echo Generate it with: gradle wrapper  ^(or open the project in Android Studio^).
  exit /b 1
)

set DEFAULT_JVM_OPTS="-Xmx64m" "-Xms64m"

if defined JAVA_HOME goto setJavaHome
set JAVA_EXE=java
goto runJava

:setJavaHome
set JAVA_EXE=%JAVA_HOME%\bin\java.exe

:runJava
"%JAVA_EXE%" %DEFAULT_JVM_OPTS% %JAVA_OPTS% %GRADLE_OPTS% -classpath "%CLASSPATH%" org.gradle.wrapper.GradleWrapperMain %*
endlocal
