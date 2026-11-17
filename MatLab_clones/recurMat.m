function M = recurMat(U)

n=size(U,2);
M=zeros(2,2);
M(1,1)=1;
M(2,2)=1;
for j=1:n
    m=[0,1;-1,sqrt(3)*U(j)];
    M=M*m;
end