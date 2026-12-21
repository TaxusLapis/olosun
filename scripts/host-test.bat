@echo off
rem Runs the synth tests on this PC (MSVC); no tablet needed. Run from the project folder.
call "%ProgramFiles%\Microsoft Visual Studio\2022\Community\VC\Auxiliary\Build\vcvars64.bat" >nul || exit /b 1
if not exist build\host mkdir build\host
set C=app\src\main\cpp
cl /nologo /EHsc /O2 /std:c++17 /D_USE_MATH_DEFINES /Fobuild\host\ /Febuild\host\synth_test.exe %C%\synth_test.cpp %C%\synth.cpp %C%\wavetable.cpp >build\host\cl.log || (type build\host\cl.log & exit /b 1)
build\host\synth_test.exe || exit /b 1
cl /nologo /EHsc /O2 /std:c++17 /Fobuild\host\ /Febuild\host\fx_test.exe %C%\fx_test.cpp %C%\fx.cpp %C%\drums.cpp >build\host\cl.log || (type build\host\cl.log & exit /b 1)
build\host\fx_test.exe
