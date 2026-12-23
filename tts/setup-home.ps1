# Sets up only the ignored venv. Does not start training or download a corpus.
param([string]$Python = "python")
$ErrorActionPreference = 'Stop'
$envDir = Join-Path $PSScriptRoot '.venv'
$exe = Join-Path $envDir 'Scripts/python.exe'
if (!(Test-Path -LiteralPath $exe)) {
    & $Python -m venv $envDir
    if ($LASTEXITCODE) { throw 'Python venv failed' }
}
& $exe -m pip install --only-binary=:all: torch==2.10.0 --index-url https://download.pytorch.org/whl/cu128
if ($LASTEXITCODE) { throw 'PyTorch installation failed' }
& $exe -m pip install --only-binary=:all: numpy==2.3.5
if ($LASTEXITCODE) { throw 'NumPy installation failed' }
& $exe -m pip check
if ($LASTEXITCODE) { throw 'Broken Python environment' }
& $exe -m unittest discover -s $PSScriptRoot -v
if ($LASTEXITCODE) { throw 'Tests failed' }
& $exe (Join-Path $PSScriptRoot 'check_gpu.py')
if ($LASTEXITCODE) { throw 'GPU test failed. Check the NVIDIA driver and CUDA-enabled torch wheel.' }
